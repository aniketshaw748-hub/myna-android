// SPDX-License-Identifier: GPL-3.0-only
//! The mood model's tokenizer, a port of what Hugging Face `tokenizers` does with the shipped
//! `tokenizer.json` (XLM-R SentencePiece Unigram, pruned to 15,986 pieces):
//!   1. normaliser `Precompiled`: SentencePiece's compiled nmt_nfkc map (a darts double-array trie),
//!      applied grapheme by grapheme exactly as `tokenizers` does it;
//!   2. pre-tokeniser `WhitespaceSplit` then `Metaspace` (U+2581 before every word);
//!   3. model `Unigram`: Viterbi best path over the pieces, unknown characters scored
//!      min score - 10 and runs of them fused into one `<unk>`;
//!   4. `<s>` ... `</s>`, truncated to `max_tokens` in all.
//! Proven against the Python tokenizer by tests/data/golden_50_w8.jsonl and tokenizer_extra.jsonl.

use std::collections::HashMap;
use std::fs;
use std::path::Path;

use anyhow::{anyhow, bail, Context, Result};
use serde_json::Value;
use unicode_segmentation::UnicodeSegmentation;

const SPACE: char = '\u{2581}';
const UNK_PENALTY: f64 = 10.0;

pub struct Tokenizer {
    pieces: HashMap<String, (u32, f64)>,
    longest_piece: usize,
    unk_id: u32,
    unk_score: f64,
    bos: u32,
    eos: u32,
    /// `<s>`, `<mask>`...: matched in the raw text before anything else, longest first.
    specials: Vec<(String, u32)>,
    norm: Precompiled,
}

impl Tokenizer {
    pub fn load(path: &Path) -> Result<Self> {
        let text = fs::read_to_string(path).with_context(|| format!("reading {}", path.display()))?;
        let json: Value = serde_json::from_str(&text)?;
        let model = &json["model"];
        if model["type"] != "Unigram" {
            bail!("tokenizer is not Unigram");
        }
        let unk_id = model["unk_id"].as_u64().ok_or_else(|| anyhow!("tokenizer has no unk_id"))? as u32;
        let vocab = model["vocab"].as_array().ok_or_else(|| anyhow!("tokenizer has no vocab"))?;
        // Special tokens are matched in the raw text before normalising (as `tokenizers` does) and
        // never come out of the model's own search.
        let mut specials: Vec<(String, u32)> = json["added_tokens"]
            .as_array()
            .map(|a| {
                a.iter()
                    .filter(|t| t["special"] == true)
                    .filter_map(|t| Some((t["content"].as_str()?.to_string(), t["id"].as_u64()? as u32)))
                    .collect()
            })
            .unwrap_or_default();
        specials.sort_by(|a, b| b.0.len().cmp(&a.0.len()));
        let special: Vec<u32> = specials.iter().map(|s| s.1).collect();
        let mut pieces = HashMap::with_capacity(vocab.len());
        let mut min_score = f64::INFINITY;
        let mut longest_piece = 1;
        for (id, entry) in vocab.iter().enumerate() {
            let piece = entry[0].as_str().ok_or_else(|| anyhow!("bad vocab entry {id}"))?;
            let score = entry[1].as_f64().ok_or_else(|| anyhow!("bad vocab score {id}"))?;
            min_score = min_score.min(score);
            if special.contains(&(id as u32)) {
                continue;
            }
            longest_piece = longest_piece.max(piece.len());
            pieces.insert(piece.to_string(), (id as u32, score));
        }
        let special_id = |name: &str| -> Result<u32> {
            json["post_processor"]["special_tokens"][name]["ids"][0]
                .as_u64()
                .map(|i| i as u32)
                .ok_or_else(|| anyhow!("tokenizer has no {name}"))
        };
        let charsmap = json["normalizer"]["precompiled_charsmap"]
            .as_str()
            .ok_or_else(|| anyhow!("tokenizer has no precompiled normaliser"))?;
        Ok(Self {
            pieces,
            longest_piece,
            unk_id,
            unk_score: min_score - UNK_PENALTY,
            bos: special_id("<s>")?,
            eos: special_id("</s>")?,
            specials,
            norm: Precompiled::new(&base64(charsmap)?)?,
        })
    }

    /// Token ids for `text`, `<s>` and `</s>` included, at most `max_tokens` in all.
    pub fn encode(&self, text: &str, max_tokens: usize) -> Vec<u32> {
        let mut ids = vec![self.bos];
        let room = max_tokens.saturating_sub(2);
        let mut rest = text;
        while !rest.is_empty() && ids.len() - 1 < room {
            // The next special token in the raw text, if any (earliest, then longest).
            let found = self
                .specials
                .iter()
                .filter_map(|(s, id)| rest.find(s.as_str()).map(|at| (at, s.len(), *id)))
                .min_by(|a, b| a.0.cmp(&b.0).then(b.1.cmp(&a.1)));
            let (plain, special) = match found {
                Some((at, len, id)) => (&rest[..at], Some((at + len, id))),
                None => (rest, None),
            };
            self.encode_plain(plain, room, &mut ids);
            match special {
                Some((end, id)) => {
                    if ids.len() - 1 < room {
                        ids.push(id);
                    }
                    rest = &rest[end..];
                }
                None => rest = "",
            }
        }
        ids.push(self.eos);
        ids
    }

    fn encode_plain(&self, text: &str, room: usize, ids: &mut Vec<u32>) {
        let normal = self.norm.normalize(text);
        for word in normal.split(char::is_whitespace).filter(|w| !w.is_empty()) {
            let word = if word.starts_with(SPACE) { word.to_string() } else { format!("{SPACE}{word}") };
            // Metaspace splits at U+2581 and keeps it at the front of the next part.
            let mut parts = Vec::new();
            let mut start = 0;
            for (i, c) in word.char_indices() {
                if c == SPACE && i > start {
                    parts.push(&word[start..i]);
                    start = i;
                }
            }
            parts.push(&word[start..]);
            for part in parts {
                for id in self.viterbi(part) {
                    if ids.len() - 1 >= room {
                        return;
                    }
                    ids.push(id);
                }
            }
        }
    }

    fn viterbi(&self, s: &str) -> Vec<u32> {
        let n = s.len();
        // best[end] = (score, start, id) of the best path that ends at byte `end`.
        let mut best: Vec<Option<(f64, usize, u32)>> = vec![None; n + 1];
        best[0] = Some((0.0, 0, 0));
        let mut starts = s.char_indices().map(|(i, _)| i).peekable();
        while let Some(start) = starts.next() {
            let Some((here, _, _)) = best[start] else { continue };
            let char_end = starts.peek().copied().unwrap_or(n);
            let mut single = false;
            let mut end = char_end;
            loop {
                if end - start > self.longest_piece {
                    break;
                }
                if let Some(&(id, score)) = self.pieces.get(&s[start..end]) {
                    let candidate = here + score;
                    if best[end].map_or(true, |(b, _, _)| candidate > b) {
                        best[end] = Some((candidate, start, id));
                    }
                    if end == char_end {
                        single = true;
                    }
                }
                if end == n {
                    break;
                }
                end += s[end..].chars().next().map_or(1, char::len_utf8);
            }
            if !single {
                let candidate = here + self.unk_score;
                if best[char_end].map_or(true, |(b, _, _)| candidate > b) {
                    best[char_end] = Some((candidate, start, self.unk_id));
                }
            }
        }
        let mut out = Vec::new();
        let mut end = n;
        while end > 0 {
            let Some((_, start, id)) = best[end] else { return vec![self.unk_id] };
            // Runs of unknown characters become one <unk>.
            if !(id == self.unk_id && out.last() == Some(&self.unk_id)) {
                out.push(id);
            }
            end = start;
        }
        out.reverse();
        out
    }
}

/// SentencePiece's precompiled normalisation map, read the way `spm_precompiled` reads it.
struct Precompiled {
    trie: Vec<u32>,
    normalized: Vec<u8>,
}

impl Precompiled {
    fn new(blob: &[u8]) -> Result<Self> {
        if blob.len() < 4 {
            bail!("normaliser map is empty");
        }
        let trie_size = u32::from_le_bytes(blob[..4].try_into().unwrap()) as usize;
        let rest = blob.get(4..4 + trie_size).ok_or_else(|| anyhow!("normaliser map is cut short"))?;
        let trie = rest.chunks_exact(4).map(|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]])).collect();
        Ok(Self { trie, normalized: blob[4 + trie_size..].to_vec() })
    }

    /// The first (shortest) entry of the map that is a prefix of `key`.
    fn transform(&self, key: &str) -> Option<&str> {
        let unit = |pos: usize| self.trie.get(pos).copied();
        let offset = |u: u32| ((u >> 10) << ((u & (1 << 9)) >> 6)) as usize;
        let mut pos = offset(unit(0)?);
        for &c in key.as_bytes() {
            if c == 0 {
                break;
            }
            pos ^= c as usize;
            let u = unit(pos)?;
            if u & ((1 << 31) | 0xff) != c as u32 {
                return None;
            }
            pos ^= offset(u);
            if (u >> 8) & 1 == 1 {
                let index = (unit(pos)? & ((1 << 31) - 1)) as usize;
                let tail = self.normalized.get(index..)?;
                let end = tail.iter().position(|&b| b == 0).unwrap_or(tail.len());
                return std::str::from_utf8(&tail[..end]).ok();
            }
        }
        None
    }

    fn normalize(&self, text: &str) -> String {
        let mut out = String::with_capacity(text.len());
        for grapheme in text.graphemes(true) {
            if grapheme.len() < 6 {
                if let Some(norm) = self.transform(grapheme) {
                    out.push_str(norm);
                    continue;
                }
            }
            for (i, c) in grapheme.char_indices() {
                match self.transform(&grapheme[i..i + c.len_utf8()]) {
                    Some(norm) => out.push_str(norm),
                    None => out.push(c),
                }
            }
        }
        out
    }
}

fn base64(text: &str) -> Result<Vec<u8>> {
    let value = |c: u8| -> Option<u32> {
        Some(match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            _ => return None,
        } as u32)
    };
    let mut out = Vec::with_capacity(text.len() * 3 / 4);
    let (mut acc, mut bits) = (0u32, 0);
    for c in text.bytes().filter(|&c| c != b'=' && !c.is_ascii_whitespace()) {
        acc = (acc << 6) | value(c).ok_or_else(|| anyhow!("normaliser map is not base64"))?;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits) as u8);
            acc &= (1 << bits) - 1;
        }
    }
    Ok(out)
}
