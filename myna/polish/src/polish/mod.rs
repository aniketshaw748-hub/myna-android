//! Polish: punctuation, capitals, paragraphs and lists for dictated text.
//!
//! The speech model (myna) gets the words right but writes almost no full
//! stops in a long dictation, and no layout. A small text model reads the words
//! and decides, for every word, whether a paragraph or list item starts there,
//! what punctuation follows it and whether it takes a capital. It never adds
//! or changes a word; a model with 12 outputs can also leave out a false start
//! (`drop`), and it runs on the CPU in a fraction of a second.
//!
//! The model reads bare lowercase words plus one hint per word: the capital
//! and the punctuation the speech model wrote on it. Those are rare but nearly
//! always right, so the model trusts them and fills in the rest.
//!
//! The model is trained and packed in OwnVoice (scripts/polish_train.py,
//! scripts/polish_export.py) and read from `<app data>/models/polish/`. Without
//! those files, text passes through unchanged, apart from `tidy`.
//!
//! After the model, `tidy` leaves out doubled words ("should should") and, when
//! the app turns it on (`set_leave_out_like`), filler "like": plain rules, no model.

mod drop;
mod encoder;
mod rules;
mod tidy;
mod wordpiece;

pub use tidy::{leave_out_like, set_leave_out_like};

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, RwLock};
use std::time::Instant;

use anyhow::{ensure, Context, Result};
use log::{debug, info, warn};
use serde::Deserialize;

use encoder::{softmax, Encoder};
use rules::{has_capital, mark, split_word, Chance, Rules};
use wordpiece::WordPiece;

/// Word pieces the model reads at once, and how far the window moves for a
/// longer dictation (the windows overlap).
const WINDOW: usize = 384;
const STRIDE: usize = 256;
/// The folder under the models directory.
pub const FOLDER: &str = "polish";
/// Newer models' folders, newest first, used instead when there: polish-4 (also leaves out doubled-word
/// stumbles, keeps emphasis) and polish-3 (12 outputs, leaves out false starts) live beside the older
/// polish-1/2 files, so an app that only knows `polish/` keeps working and one that knows these folders
/// gets the newer model without the older files being replaced.
pub const NEWER_FOLDERS: [&str; 2] = ["polish-4", "polish-3"];
/// Hints: 2 (capital or not) x 5 (punctuation after the word).
const HINTS: usize = 10;

#[derive(Deserialize)]
struct Settings {
    rules: Rules,
    cls: u32,
    sep: u32,
    unk: u32,
}

pub struct Polisher {
    encoder: Encoder,
    pieces: WordPiece,
    settings: Settings,
    /// Run `tidy` on what the model wrote (off only in the worked-example test, which checks the model alone).
    tidy: bool,
}

/// What the speech model wrote on this word, as the model was taught to read
/// it: capital + 2 x punctuation class.
fn hint(word: &str) -> u32 {
    let (bare, punct) = split_word(word);
    (usize::from(has_capital(bare)) + 2 * punct) as u32
}

impl Polisher {
    pub fn load(dir: &Path) -> Result<Self> {
        let settings: Settings = serde_json::from_str(
            &fs::read_to_string(dir.join("polish.json")).context("reading polish.json")?,
        )?;
        let encoder = Encoder::load(&dir.join("polish.bin"))?;
        let pieces = WordPiece::load(&dir.join("vocab.txt"), settings.unk)?;
        // A model folder that does not fit this code must fail here, not in
        // the middle of a dictation.
        ensure!(
            encoder.labels == 10 || encoder.labels == 12,
            "polish model has {} outputs, expected 10 (or 12 with false starts)",
            encoder.labels
        );
        ensure!(WINDOW <= encoder.max_positions, "polish model reads under {WINDOW} pieces");
        ensure!(encoder.type_vocab >= HINTS, "polish model was trained without hints");
        ensure!(pieces.len() <= encoder.vocab, "vocab.txt has more pieces than the model");
        for id in [settings.cls, settings.sep, settings.unk] {
            ensure!((id as usize) < encoder.vocab, "polish.json names piece {id}, past the model's");
        }
        ensure!(settings.rules.apart >= 1, "polish.json: apart must be at least 1");
        Ok(Self { encoder, pieces, settings, tidy: true })
    }

    /// The model's chances for every word, and (12 outputs) the chance it was abandoned.
    fn chances(&self, words: &[&str]) -> (Vec<Chance>, Vec<f32>) {
        let mut ids: Vec<u32> = Vec::new();
        let mut types: Vec<u32> = Vec::new();
        // Each word's first piece. A word with no pieces gets no answer.
        let mut first: Vec<Option<usize>> = Vec::with_capacity(words.len());
        for word in words {
            let pieces = self.pieces.pieces(split_word(word).0);
            first.push((!pieces.is_empty()).then_some(ids.len()));
            for (k, id) in pieces.into_iter().enumerate() {
                ids.push(id);
                types.push(if k == 0 { hint(word) } else { 0 });
            }
        }
        let unchanged = Chance { brk: [1.0, 0.0, 0.0], punct: [1.0, 0.0, 0.0, 0.0, 0.0], case: [1.0, 0.0] };
        let mut out = vec![unchanged; words.len()];
        let mut dropped = vec![0.0f32; words.len()];
        let labels = self.encoder.labels;
        // How far from a window edge the kept answer for each word sat: where
        // windows overlap, the one with more text on both sides wins.
        let mut margin: Vec<isize> = vec![-1; words.len()];
        let room = WINDOW - 2;
        let mut start = 0;
        loop {
            let end = ids.len().min(start + room);
            let mut window_ids = Vec::with_capacity(end - start + 2);
            window_ids.push(self.settings.cls);
            window_ids.extend_from_slice(&ids[start..end]);
            window_ids.push(self.settings.sep);
            let mut window_types = Vec::with_capacity(window_ids.len());
            window_types.push(0);
            window_types.extend_from_slice(&types[start..end]);
            window_types.push(0);
            let size = window_ids.len();
            let logits = self.encoder.logits(&window_ids, &window_types);
            for (w, piece) in first.iter().enumerate() {
                let Some(piece) = *piece else { continue };
                if piece < start || piece >= end {
                    continue;
                }
                let at = piece - start + 1;
                let here = at.min(size - 1 - at) as isize;
                if here > margin[w] {
                    margin[w] = here;
                    let mut row = [0.0f32; 12];
                    row[..labels].copy_from_slice(&logits[at * labels..at * labels + labels]);
                    softmax(&mut row[0..3]);
                    softmax(&mut row[3..8]);
                    softmax(&mut row[8..10]);
                    out[w] = Chance {
                        brk: row[0..3].try_into().unwrap(),
                        punct: row[3..8].try_into().unwrap(),
                        case: row[8..10].try_into().unwrap(),
                    };
                    if labels == 12 {
                        softmax(&mut row[10..12]);
                        dropped[w] = row[11];
                    }
                }
            }
            if end == ids.len() {
                return (out, dropped);
            }
            start += STRIDE;
        }
    }

    /// `text` with punctuation and capitals set, and `//` / `*` where a
    /// paragraph or list item starts, then tidied (`tidy`: doubled words, and
    /// filler "like" when that is on). Marker tokens already in `text` are not
    /// words and are left out. Text the (English) model should not touch
    /// comes back as it is.
    pub fn mark(&self, text: &str) -> String {
        let marked = self.mark_only(text);
        if self.tidy && is_polishable(text) {
            tidy::tidy(&marked, tidy::leave_out_like())
        } else {
            marked
        }
    }

    /// `mark` without `tidy`: the model and its rules alone.
    fn mark_only(&self, text: &str) -> String {
        if !is_polishable(text) {
            return text.to_string();
        }
        let words: Vec<&str> = text
            .split_whitespace()
            .filter(|word| *word != "//" && *word != "*")
            .collect();
        let (mut chances, dropped) = self.chances(&words);
        let Some(at) = self.settings.rules.drop_at else {
            return mark(&words, &chances, &self.settings.rules);
        };
        // Leave out false starts. The first word kept after a run takes over the run's start: if the
        // run opened a sentence or a paragraph, so does its restart.
        let keep = drop::keep(&words, &dropped, at, self.settings.rules.short_drop_at);
        let mut kept_words = Vec::with_capacity(words.len());
        let mut kept_chances = Vec::with_capacity(words.len());
        let mut opened: Option<usize> = None;
        for (i, word) in words.iter().enumerate() {
            if !keep[i] {
                opened.get_or_insert(i);
                continue;
            }
            if let Some(first) = opened.take() {
                chances[i].brk = chances[first].brk;
                if first == 0 || has_capital(split_word(words[first]).0) {
                    chances[i].case = chances[first].case;
                }
            }
            kept_words.push(*word);
            kept_chances.push(chances[i].clone());
        }
        if kept_words.is_empty() {
            return mark(&words, &chances, &self.settings.rules);
        }
        mark(&kept_words, &kept_chances, &self.settings.rules)
    }
}

static LOADED: RwLock<Option<Arc<Polisher>>> = RwLock::new(None);

/// Loads the model from `<models_dir>/polish/` on a background thread, so the
/// first dictation does not wait for it. Does nothing when the files are absent.
pub fn init(models_dir: PathBuf) {
    let dir = NEWER_FOLDERS
        .iter()
        .map(|f| models_dir.join(f))
        .find(|d| d.join("polish.bin").exists())
        .unwrap_or_else(|| models_dir.join(FOLDER));
    if !dir.join("polish.bin").exists() {
        info!("No polish model at {}; text is left as the speech model wrote it", dir.display());
        return;
    }
    std::thread::spawn(move || {
        let started = Instant::now();
        match Polisher::load(&dir) {
            Ok(polisher) => {
                info!("Polish model loaded from {} in {:?}", dir.display(), started.elapsed());
                *LOADED.write().unwrap_or_else(|e| e.into_inner()) = Some(Arc::new(polisher));
            }
            Err(e) => warn!("Polish model at {} could not be loaded: {e:#}", dir.display()),
        }
    });
}

/// Is `text` something the (English) model should touch: are its letters
/// mostly Latin ones?
fn is_polishable(text: &str) -> bool {
    let letters = text.chars().filter(|c| c.is_alphabetic()).count();
    let ascii = text.chars().filter(|c| c.is_ascii_alphabetic()).count();
    letters > 0 && ascii * 10 >= letters * 9
}

/// Polishes `text` when the model is loaded; otherwise only tidies it (`tidy`).
/// The result carries layout markers for `apply_layout_markers`.
pub fn polish(text: &str) -> String {
    let polisher = LOADED.read().unwrap_or_else(|e| e.into_inner()).clone();
    let Some(polisher) = polisher else {
        return if is_polishable(text) { tidy::tidy(text, tidy::leave_out_like()) } else { text.to_string() };
    };
    let started = Instant::now();
    let out = polisher.mark(text);
    debug!("Polished {} words in {:?}", text.split_whitespace().count(), started.elapsed());
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Deserialize)]
    struct Golden {
        text: String,
        hints: Vec<u32>,
        pieces: Vec<u32>,
        probs: GoldenChances,
        marked: String,
    }

    #[derive(Deserialize)]
    struct GoldenChances {
        brk: Vec<[f32; 3]>,
        punct: Vec<[f32; 5]>,
        case: Vec<[f32; 2]>,
    }

    #[derive(Deserialize)]
    struct PieceCase {
        word: String,
        pieces: Vec<u32>,
    }

    fn model_dir() -> Option<PathBuf> {
        let dir = std::env::var("POLISH_MODEL_DIR").ok().map(PathBuf::from);
        if dir.is_none() {
            eprintln!("POLISH_MODEL_DIR not set; skipping");
        }
        dir
    }

    /// Checks this code against the worked examples packed with a model:
    /// the same hints and pieces, the same chances (a different maths library
    /// allows a small gap) and the same marked text. Runs when
    /// POLISH_MODEL_DIR points at a packed model; skipped otherwise. OwnVoice's
    /// polish-check crate runs these tests without building the whole app.
    #[test]
    fn matches_the_worked_examples() {
        let Some(dir) = model_dir() else { return };
        let mut polisher = Polisher::load(&dir).expect("load the polish model");
        // The worked examples are the model and the rules as OwnVoice's Python gives them; leaving out
        // false starts is checked on its own (drop.rs tests, OwnVoice scripts/v5_dropguard.py).
        polisher.settings.rules.drop_at = None;
        polisher.tidy = false;
        let golden: Vec<Golden> =
            serde_json::from_str(&fs::read_to_string(dir.join("golden.json")).unwrap()).unwrap();
        assert!(!golden.is_empty());
        let mut worst = 0.0f32;
        for example in &golden {
            let words: Vec<&str> = example.text.split_whitespace().collect();
            let hints: Vec<u32> = words.iter().map(|w| hint(w)).collect();
            assert_eq!(hints, example.hints, "hints of {:?}", example.text);
            let pieces: Vec<u32> = words
                .iter()
                .flat_map(|w| polisher.pieces.pieces(split_word(w).0))
                .collect();
            assert_eq!(pieces, example.pieces, "pieces of {:?}", example.text);

            let started = Instant::now();
            let (chances, _) = polisher.chances(&words);
            let took = started.elapsed();
            for (w, chance) in chances.iter().enumerate() {
                let pairs = chance
                    .brk
                    .iter()
                    .zip(&example.probs.brk[w])
                    .chain(chance.punct.iter().zip(&example.probs.punct[w]))
                    .chain(chance.case.iter().zip(&example.probs.case[w]));
                for (mine, theirs) in pairs {
                    worst = worst.max((mine - theirs).abs());
                }
            }
            assert_eq!(polisher.mark(&example.text), example.marked);
            eprintln!("{} words in {:?}", words.len(), took);
        }
        eprintln!("largest gap in a chance: {worst}");
        assert!(worst < 0.02, "chances differ from the worked examples by {worst}");
    }

    /// The tokenizer against the real one, on every distinct word of the test
    /// dictations plus awkward ones (accents, other scripts, symbols).
    #[test]
    fn splits_words_like_the_real_tokenizer() {
        let Some(dir) = model_dir() else { return };
        let polisher = Polisher::load(&dir).expect("load the polish model");
        let cases: Vec<PieceCase> =
            serde_json::from_str(&fs::read_to_string(dir.join("pieces.json")).unwrap()).unwrap();
        assert!(cases.len() > 1000);
        for case in &cases {
            assert_eq!(polisher.pieces.pieces(&case.word), case.pieces, "pieces of {:?}", case.word);
        }
        eprintln!("{} words split the same", cases.len());
    }

    #[test]
    fn leaves_other_scripts_alone() {
        assert!(is_polishable("so this is fine"));
        assert!(!is_polishable("यह हिंदी है"));
        assert!(!is_polishable("123 ..."));
    }
}
