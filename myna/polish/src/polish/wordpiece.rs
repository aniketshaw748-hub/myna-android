//! BERT's uncased WordPiece tokenizer, for the polish model's input. Gives the
//! same pieces as the `tokenizers` library the model was trained with
//! (BertNormalizer, BertPreTokenizer, WordPiece): controls dropped, accents
//! stripped, lowercase, punctuation split off, then greedy longest match
//! against the word list (`vocab.txt`), `##` marking a continuation.

use std::collections::HashMap;
use std::fs;
use std::path::Path;

use anyhow::{Context, Result};
use unicode_categories::UnicodeCategories;
use unicode_normalization::UnicodeNormalization;

const CONTINUATION: &str = "##";
/// Longer words than this are one unknown piece, as in BERT.
const MAX_WORD_CHARS: usize = 100;

pub struct WordPiece {
    ids: HashMap<String, u32>,
    unknown: u32,
}

impl WordPiece {
    pub fn load(vocab: &Path, unknown: u32) -> Result<Self> {
        let text = fs::read_to_string(vocab).with_context(|| format!("reading {}", vocab.display()))?;
        let ids = text
            .lines()
            .enumerate()
            .map(|(id, piece)| (piece.to_string(), id as u32))
            .collect();
        Ok(Self { ids, unknown })
    }

    /// How many pieces the word list holds.
    pub fn len(&self) -> usize {
        self.ids.len()
    }

    /// The pieces of one word (text without spaces). Empty when nothing in
    /// the word is text, such as a lone control character.
    pub fn pieces(&self, word: &str) -> Vec<u32> {
        let mut out = Vec::new();
        for part in basic_tokens(word) {
            self.word_pieces(&part, &mut out);
        }
        out
    }

    fn word_pieces(&self, token: &str, out: &mut Vec<u32>) {
        let chars: Vec<char> = token.chars().collect();
        if chars.len() > MAX_WORD_CHARS {
            out.push(self.unknown);
            return;
        }
        let first = out.len();
        let mut start = 0;
        while start < chars.len() {
            let mut end = chars.len();
            let mut found = None;
            while end > start {
                let mut piece = String::new();
                if start > 0 {
                    piece.push_str(CONTINUATION);
                }
                piece.extend(&chars[start..end]);
                if let Some(&id) = self.ids.get(&piece) {
                    found = Some(id);
                    break;
                }
                end -= 1;
            }
            match found {
                Some(id) => out.push(id),
                None => {
                    // One piece that is not in the list makes the whole word unknown.
                    out.truncate(first);
                    out.push(self.unknown);
                    return;
                }
            }
            start = end;
        }
    }
}

/// Drop controls, strip accents, lowercase, and split punctuation into tokens
/// of its own. The word is lowercased first as well, as the training code
/// lowercases before it calls the tokenizer.
fn basic_tokens(word: &str) -> Vec<String> {
    let mut tokens = Vec::new();
    let mut current = String::new();
    let lowered = word.to_lowercase();
    let cleaned = lowered
        .chars()
        .filter(|&c| c != '\0' && c != '\u{fffd}' && !is_control(c));
    let stripped = cleaned.nfd().filter(|c| !c.is_mark_nonspacing());
    for c in stripped.flat_map(char::to_lowercase) {
        if c.is_whitespace() {
            flush(&mut current, &mut tokens);
        } else if c.is_ascii_punctuation() || c.is_punctuation() || is_cjk(c) {
            flush(&mut current, &mut tokens);
            tokens.push(c.to_string());
        } else {
            current.push(c);
        }
    }
    flush(&mut current, &mut tokens);
    tokens
}

fn flush(current: &mut String, tokens: &mut Vec<String>) {
    if !current.is_empty() {
        tokens.push(std::mem::take(current));
    }
}

/// Control, format, unassigned and private-use characters, which BERT drops
/// (tab and line ends count as spaces instead).
fn is_control(c: char) -> bool {
    !matches!(c, '\t' | '\n' | '\r') && c.is_other()
}

/// Han characters, each a token of its own in BERT.
fn is_cjk(c: char) -> bool {
    matches!(
        c as u32,
        0x4E00..=0x9FFF
            | 0x3400..=0x4DBF
            | 0x20000..=0x2A6DF
            | 0x2A700..=0x2B73F
            | 0x2B740..=0x2B81F
            | 0x2B920..=0x2CEAF
            | 0xF900..=0xFAFF
            | 0x2F800..=0x2FA1F
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_punctuation_and_strips_accents() {
        assert_eq!(basic_tokens("Café's"), ["cafe", "'", "s"]);
        assert_eq!(basic_tokens("cloud.md"), ["cloud", ".", "md"]);
        assert_eq!(basic_tokens("3.5"), ["3", ".", "5"]);
        assert!(basic_tokens("\u{200b}").is_empty());
    }
}
