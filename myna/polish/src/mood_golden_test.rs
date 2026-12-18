// SPDX-License-Identifier: GPL-3.0-only
//! The mood model against the 50 saved answers of the Python reference (meme-intel
//! `scripts/export_w8.py`, which scored TEST macro-F1 0.767 like PyTorch): token ids exact, the 11
//! logits within 1e-3, class and offer exact. Also tokenizer ids for 22 harder texts (accents, emoji,
//! curly quotes, full-width, Devanagari, long text) from the Python `tokenizers` library, and the cost
//! on this computer (one thread): load time, time per message, memory.
//!
//!   cargo test --release mood -- --nocapture

use std::path::PathBuf;
use std::time::Instant;

use serde_json::Value;

use crate::mood::{MoodModel, MOODS};

const LOGIT_TOLERANCE: f32 = 1e-3;
const OFFER_THRESHOLD: f32 = 0.39;
const CLASSES: [&str; MOODS] =
    ["sarcastic", "joking", "annoyed", "sad", "affectionate", "celebrating", "grateful", "shocked", "awkward", "neutral"];

fn model_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../src/main/assets/mood-v1")
}

fn lines(name: &str) -> Vec<Value> {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("tests/data").join(name);
    std::fs::read_to_string(path).unwrap().lines().filter(|l| !l.trim().is_empty()).map(|l| serde_json::from_str(l).unwrap()).collect()
}

fn ids(v: &Value) -> Vec<u32> {
    v.as_array().unwrap().iter().map(|x| x.as_u64().unwrap() as u32).collect()
}

#[cfg(windows)]
fn memory_mb() -> (f64, f64) {
    #[repr(C)]
    #[derive(Default)]
    struct Counters {
        cb: u32,
        page_faults: u32,
        peak_working_set: usize,
        working_set: usize,
        a: usize,
        b: usize,
        c: usize,
        d: usize,
        pagefile: usize,
        peak_pagefile: usize,
    }
    #[link(name = "kernel32")]
    extern "system" {
        fn GetCurrentProcess() -> isize;
        fn K32GetProcessMemoryInfo(process: isize, counters: *mut Counters, cb: u32) -> i32;
    }
    let mut c = Counters { cb: std::mem::size_of::<Counters>() as u32, ..Default::default() };
    // SAFETY: plain Win32 call with a correctly sized struct.
    unsafe { K32GetProcessMemoryInfo(GetCurrentProcess(), &mut c, c.cb) };
    (c.working_set as f64 / 1e6, c.peak_working_set as f64 / 1e6)
}

#[cfg(not(windows))]
fn memory_mb() -> (f64, f64) {
    (0.0, 0.0)
}

#[test]
fn mood_tokenizer_matches_python_on_hard_texts() {
    let model = MoodModel::load(&model_dir(), false).expect("load");
    let mut wrong = Vec::new();
    for g in lines("tokenizer_extra.jsonl") {
        let text = g["text"].as_str().unwrap();
        let got = model.tokens(text);
        if got != ids(&g["token_ids"]) {
            wrong.push(format!("{text:?}: got {got:?}, want {:?}", ids(&g["token_ids"])));
        }
    }
    assert!(wrong.is_empty(), "tokenizer differs:\n{}", wrong.join("\n"));
}

/// One test so the memory numbers are measured in order: int8 model first, then the fp32 one.
#[test]
fn mood_golden_50_and_cost() {
    let golden = lines("golden_50_w8.jsonl");
    assert_eq!(golden.len(), 50);
    let (before, _) = memory_mb();
    let t0 = Instant::now();
    let model = MoodModel::load(&model_dir(), false).expect("load");
    let load_ms = t0.elapsed().as_secs_f64() * 1e3;
    let (after_load, peak_load) = memory_mb();
    let mut worst = 0.0f32;
    let mut problems = Vec::new();
    for g in &golden {
        let text = g["text"].as_str().unwrap();
        let tokens = model.tokens(text);
        if tokens != ids(&g["token_ids"]) {
            problems.push(format!("tokens differ for {text:?}"));
            continue;
        }
        let r = model.read(text);
        for (i, want) in g["logits"].as_array().unwrap().iter().enumerate() {
            let d = (r.logits[i] - want.as_f64().unwrap() as f32).abs();
            worst = worst.max(d);
            if d > LOGIT_TOLERANCE {
                problems.push(format!("{text:?} logit {i}: {} vs {}", r.logits[i], want));
            }
        }
        let top = (0..MOODS).max_by(|&a, &b| r.moods[a].total_cmp(&r.moods[b])).unwrap();
        if CLASSES[top] != g["class"].as_str().unwrap() {
            problems.push(format!("{text:?}: class {} vs {}", CLASSES[top], g["class"]));
        }
        if (r.moods[top] - g["class_prob"].as_f64().unwrap() as f32).abs() > LOGIT_TOLERANCE {
            problems.push(format!("{text:?}: class prob {} vs {}", r.moods[top], g["class_prob"]));
        }
        if (r.meme - g["p_meme_worthy"].as_f64().unwrap() as f32).abs() > LOGIT_TOLERANCE {
            problems.push(format!("{text:?}: p meme {} vs {}", r.meme, g["p_meme_worthy"]));
        }
        let offer = if r.meme >= OFFER_THRESHOLD { 1 } else { 0 };
        if offer != g["offer"].as_i64().unwrap() {
            problems.push(format!("{text:?}: offer {offer} vs {}", g["offer"]));
        }
    }
    assert!(problems.is_empty(), "golden mismatches:\n{}", problems.join("\n"));

    // Speed: every golden message once to warm up, then 5 rounds; median and slowest per message.
    let texts: Vec<&str> = golden.iter().map(|g| g["text"].as_str().unwrap()).collect();
    let time = |m: &MoodModel| -> (f64, f64, f64) {
        for t in &texts {
            m.read(t);
        }
        let mut ms = Vec::new();
        for _ in 0..5 {
            for t in &texts {
                let s = Instant::now();
                m.read(t);
                ms.push(s.elapsed().as_secs_f64() * 1e3);
            }
        }
        ms.sort_by(f64::total_cmp);
        (ms[ms.len() / 2], ms[ms.len() * 95 / 100], ms[ms.len() - 1])
    };
    let (median, p95, slowest) = time(&model);
    let (_, peak_int8) = memory_mb();
    let weights_int8 = model.weight_bytes() as f64 / 1e6;
    drop(model);
    let t1 = Instant::now();
    let wide = MoodModel::load(&model_dir(), true).expect("load wide");
    let load_wide_ms = t1.elapsed().as_secs_f64() * 1e3;
    let (wmedian, wp95, wslowest) = time(&wide);
    let (_, peak_wide) = memory_mb();
    let weights_wide = wide.weight_bytes() as f64 / 1e6;
    let longest = texts.iter().map(|t| wide.tokens(t).len()).max().unwrap();
    println!("MOOD golden: 50/50 tokens exact, classes and offers exact, worst logit difference {worst:.2e}");
    println!(
        "MOOD int8-in-memory (shipped mode): load {load_ms:.0} ms, weights held {weights_int8:.1} MB, \
         per message median {median:.1} ms, p95 {p95:.1} ms, slowest {slowest:.1} ms (longest {longest} tokens), \
         process memory {before:.0} MB before -> {after_load:.0} MB after load, peak {peak_load:.0} MB at load, {peak_int8:.0} MB after reading"
    );
    println!(
        "MOOD fp32-in-memory: load {load_wide_ms:.0} ms, weights held {weights_wide:.1} MB, per message median {wmedian:.1} ms, \
         p95 {wp95:.1} ms, slowest {wslowest:.1} ms, process peak {peak_wide:.0} MB"
    );
    assert!(worst <= LOGIT_TOLERANCE);
}
