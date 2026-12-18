// SPDX-License-Identifier: GPL-3.0-only
//! The keyboard's mood model (meme-intel, `design/gboard-parity/meme-intel/ship/MODEL_CARD.md`):
//! a fine-tuned multilingual-e5-small (BERT, 12 layers, hidden 384, post-LayerNorm) that reads one
//! chat message and gives 10 mood probabilities plus p(a reaction meme is welcome).
//!
//! Why its own forward pass: `polish/encoder.rs` (shared, byte-identical with Myna for desktop, not
//! to be edited here) only reads fp16 `MYNAPOL1` files and keeps fp32 weights. This model ships as
//! int8 rows + fp32 row scales (`meme_mood_e5s_w8.npz`) and is kept int8 in memory (about 30 MB
//! instead of 108 MB): each weight matrix is widened to fp32 just before its matmul, giving the
//! very same numbers as widening at load. Same maths and the same `matrixmultiply` sgemm as the
//! polish encoder; the reference is `meme-intel/scripts/export_w8.py` `forward()`.

pub mod npz;
pub mod tokenizer;

use std::fs;
use std::path::Path;

use anyhow::{anyhow, bail, Result};
use serde_json::Value;

use npz::{Array, Data};
use tokenizer::Tokenizer;

pub const MOODS: usize = 10;
pub const OUTPUTS: usize = 11;
const EPS: f32 = 1e-12;

/// The model's answer for one message.
#[derive(Clone, Debug)]
pub struct Reading {
    #[allow(dead_code)] // read by the golden test
    pub logits: [f32; OUTPUTS],
    /// Softmax of the 10 mood logits at the calibrated temperature.
    pub moods: [f32; MOODS],
    /// Sigmoid of the 11th logit.
    pub meme: f32,
}

struct Matrix {
    rows: usize,
    cols: usize,
    q: Vec<i8>,
    scale: Vec<f32>,
    /// Filled when the model is loaded with fp32 weights (faster, about 4x the memory).
    wide: Option<Vec<f32>>,
}

impl Matrix {
    fn row_into(&self, r: usize, out: &mut [f32]) {
        let s = self.scale[r];
        for (o, &q) in out.iter_mut().zip(&self.q[r * self.cols..(r + 1) * self.cols]) {
            *o = q as f32 * s;
        }
    }

    fn widen(&self) -> Vec<f32> {
        let mut w = vec![0.0f32; self.rows * self.cols];
        for (r, row) in w.chunks_exact_mut(self.cols).enumerate() {
            self.row_into(r, row);
        }
        w
    }

    #[allow(dead_code)] // the golden test's memory report
    fn bytes(&self) -> usize {
        self.q.len() + 4 * self.scale.len() + self.wide.as_ref().map_or(0, |w| 4 * w.len())
    }
}

struct Linear {
    weight: Matrix,
    bias: Vec<f32>,
}

struct Norm {
    weight: Vec<f32>,
    bias: Vec<f32>,
}

struct Layer {
    query: Linear,
    key: Linear,
    value: Linear,
    attention_out: Linear,
    attention_norm: Norm,
    intermediate: Linear,
    out: Linear,
    out_norm: Norm,
}

pub struct MoodModel {
    tokenizer: Tokenizer,
    max_tokens: usize,
    temperature: f32,
    hidden: usize,
    heads: usize,
    word: Matrix,
    position: Matrix,
    token_type: Matrix,
    embedding_norm: Norm,
    layers: Vec<Layer>,
    head: Linear,
}

impl MoodModel {
    /// Loads `meme_mood_e5s_w8.npz`, `tokenizer.json` and `config.json` from `dir`.
    /// `wide` = keep fp32 weights (108 MB) instead of int8 (30 MB).
    pub fn load(dir: &Path, wide: bool) -> Result<Self> {
        let config: Value = serde_json::from_str(&fs::read_to_string(dir.join("config.json"))?)?;
        let classes = config["classes"].as_array().map_or(0, |c| c.len());
        if classes != MOODS {
            bail!("mood config has {classes} classes, expected {MOODS}");
        }
        let max_tokens = config["max_tokens"].as_u64().unwrap_or(64) as usize;
        let temperature = config["temperature"].as_f64().ok_or_else(|| anyhow!("mood config has no temperature"))? as f32;
        let weights_file = config["weights_file_rust"].as_str().unwrap_or("meme_mood_e5s_w8.npz");
        let tokenizer = Tokenizer::load(&dir.join(config["tokenizer_file"].as_str().unwrap_or("tokenizer.json")))?;
        let mut arrays = npz::read(&dir.join(weights_file))?;
        let mut matrix = |name: &str| -> Result<Matrix> {
            let q = arrays.remove(&format!("{name}.q")).ok_or_else(|| anyhow!("mood model has no {name}"))?;
            let s = arrays.remove(&format!("{name}.s")).ok_or_else(|| anyhow!("mood model has no {name} scale"))?;
            let (Data::I8(qv), Data::F32(sv)) = (q.data, s.data) else { bail!("{name} has the wrong type") };
            if q.shape.len() != 2 || sv.len() != q.shape[0] {
                bail!("{name} has the wrong shape");
            }
            let mut m = Matrix { rows: q.shape[0], cols: q.shape[1], q: qv, scale: sv, wide: None };
            if wide {
                m.wide = Some(m.widen());
            }
            Ok(m)
        };
        let word = matrix("enc.embeddings.word_embeddings.weight")?;
        let position = matrix("enc.embeddings.position_embeddings.weight")?;
        let token_type = matrix("enc.embeddings.token_type_embeddings.weight")?;
        let mut layer_matrices = Vec::new();
        let mut l = 0;
        while let Ok(q) = matrix(&format!("enc.encoder.layer.{l}.attention.self.query.weight")) {
            let p = format!("enc.encoder.layer.{l}.");
            layer_matrices.push([
                q,
                matrix(&format!("{p}attention.self.key.weight"))?,
                matrix(&format!("{p}attention.self.value.weight"))?,
                matrix(&format!("{p}attention.output.dense.weight"))?,
                matrix(&format!("{p}intermediate.dense.weight"))?,
                matrix(&format!("{p}output.dense.weight"))?,
            ]);
            l += 1;
        }
        let head_weight = matrix("head.weight")?;
        let hidden = word.cols;
        let mut vector = |name: &str, len: usize| -> Result<Vec<f32>> {
            match arrays.remove(name) {
                Some(Array { data: Data::F32(v), .. }) if v.len() == len => Ok(v),
                _ => bail!("mood model has no {name} of {len}"),
            }
        };
        let mut layers = Vec::with_capacity(layer_matrices.len());
        for (l, [q, k, v, o, i, f]) in layer_matrices.into_iter().enumerate() {
            let p = format!("enc.encoder.layer.{l}.");
            let inter = i.rows;
            layers.push(Layer {
                query: Linear { bias: vector(&format!("{p}attention.self.query.bias"), hidden)?, weight: q },
                key: Linear { bias: vector(&format!("{p}attention.self.key.bias"), hidden)?, weight: k },
                value: Linear { bias: vector(&format!("{p}attention.self.value.bias"), hidden)?, weight: v },
                attention_out: Linear { bias: vector(&format!("{p}attention.output.dense.bias"), hidden)?, weight: o },
                attention_norm: Norm {
                    weight: vector(&format!("{p}attention.output.LayerNorm.weight"), hidden)?,
                    bias: vector(&format!("{p}attention.output.LayerNorm.bias"), hidden)?,
                },
                intermediate: Linear { bias: vector(&format!("{p}intermediate.dense.bias"), inter)?, weight: i },
                out: Linear { bias: vector(&format!("{p}output.dense.bias"), hidden)?, weight: f },
                out_norm: Norm {
                    weight: vector(&format!("{p}output.LayerNorm.weight"), hidden)?,
                    bias: vector(&format!("{p}output.LayerNorm.bias"), hidden)?,
                },
            });
        }
        if layers.is_empty() || head_weight.rows != OUTPUTS || head_weight.cols != hidden {
            bail!("mood model has an unexpected shape");
        }
        let embedding_norm = Norm {
            weight: vector("enc.embeddings.LayerNorm.weight", hidden)?,
            bias: vector("enc.embeddings.LayerNorm.bias", hidden)?,
        };
        let head = Linear { bias: vector("head.bias", OUTPUTS)?, weight: head_weight };
        // multilingual-e5-small: 12 heads of 32.
        let heads = config["heads"].as_u64().unwrap_or(12) as usize;
        if hidden % heads != 0 {
            bail!("{heads} heads do not divide {hidden}");
        }
        Ok(Self {
            tokenizer,
            max_tokens: max_tokens.min(position.rows),
            temperature,
            hidden,
            heads,
            word,
            position,
            token_type,
            embedding_norm,
            layers,
            head,
        })
    }

    /// Bytes of weights held in memory.
    #[allow(dead_code)] // the golden test's memory report
    pub fn weight_bytes(&self) -> usize {
        let mut n = self.word.bytes() + self.position.bytes() + self.token_type.bytes() + self.head.weight.bytes();
        for l in &self.layers {
            for lin in [&l.query, &l.key, &l.value, &l.attention_out, &l.intermediate, &l.out] {
                n += lin.weight.bytes() + 4 * lin.bias.len();
            }
        }
        n
    }

    pub fn tokens(&self, text: &str) -> Vec<u32> {
        self.tokenizer.encode(text, self.max_tokens)
    }

    pub fn read(&self, text: &str) -> Reading {
        let ids = self.tokens(text);
        let logits = self.logits(&ids);
        let max = logits[..MOODS].iter().copied().fold(f32::NEG_INFINITY, f32::max);
        let mut moods = [0.0f32; MOODS];
        let mut sum = 0.0;
        for (p, z) in moods.iter_mut().zip(&logits) {
            *p = ((z - max) / self.temperature).exp();
            sum += *p;
        }
        for p in &mut moods {
            *p /= sum;
        }
        let meme = 1.0 / (1.0 + (-logits[MOODS]).exp());
        Reading { logits, moods, meme }
    }

    pub fn logits(&self, ids: &[u32]) -> [f32; OUTPUTS] {
        let (n, h) = (ids.len(), self.hidden);
        let mut x = vec![0.0f32; n * h];
        let mut tmp = vec![0.0f32; h];
        for (t, row) in x.chunks_exact_mut(h).enumerate() {
            let id = (ids[t] as usize).min(self.word.rows - 1);
            self.word.row_into(id, row);
            self.position.row_into(t, &mut tmp);
            add(row, &tmp);
            self.token_type.row_into(0, &mut tmp);
            add(row, &tmp);
        }
        normalise(&mut x, &self.embedding_norm, h);
        for layer in &self.layers {
            x = self.layer(layer, x, n);
        }
        // Mean over every token (the attention mask is all ones), then the head.
        let mut pooled = vec![0.0f32; h];
        for row in x.chunks_exact(h) {
            add(&mut pooled, row);
        }
        for v in &mut pooled {
            *v /= n as f32;
        }
        let y = apply(&self.head, &pooled, 1, h, OUTPUTS);
        let mut out = [0.0f32; OUTPUTS];
        out.copy_from_slice(&y);
        out
    }

    fn layer(&self, layer: &Layer, x: Vec<f32>, n: usize) -> Vec<f32> {
        let (h, heads) = (self.hidden, self.heads);
        let d = h / heads;
        let q = apply(&layer.query, &x, n, h, h);
        let k = apply(&layer.key, &x, n, h, h);
        let v = apply(&layer.value, &x, n, h, h);
        let mut context = vec![0.0f32; n * h];
        let mut scores = vec![0.0f32; n * n];
        let scale = 1.0 / (d as f32).sqrt();
        for head in 0..heads {
            let at = head * d;
            // SAFETY: every index the strides reach lies inside q, k (n*h) and scores (n*n).
            unsafe {
                matrixmultiply::sgemm(
                    n, d, n, scale,
                    q.as_ptr().add(at), h as isize, 1,
                    k.as_ptr().add(at), 1, h as isize,
                    0.0,
                    scores.as_mut_ptr(), n as isize, 1,
                );
            }
            for row in scores.chunks_exact_mut(n) {
                softmax(row);
            }
            // SAFETY: as above; each head writes its own columns of context (n*h).
            unsafe {
                matrixmultiply::sgemm(
                    n, n, d, 1.0,
                    scores.as_ptr(), n as isize, 1,
                    v.as_ptr().add(at), h as isize, 1,
                    0.0,
                    context.as_mut_ptr().add(at), h as isize, 1,
                );
            }
        }
        let mut attended = apply(&layer.attention_out, &context, n, h, h);
        add(&mut attended, &x);
        normalise(&mut attended, &layer.attention_norm, h);
        let inter = layer.intermediate.weight.rows;
        let mut middle = apply(&layer.intermediate, &attended, n, h, inter);
        for value in &mut middle {
            *value = gelu(*value);
        }
        let mut out = apply(&layer.out, &middle, n, inter, h);
        add(&mut out, &attended);
        normalise(&mut out, &layer.out_norm, h);
        out
    }
}

/// `x` (n rows of `input`) through a linear layer: n rows of `out`.
fn apply(layer: &Linear, x: &[f32], n: usize, input: usize, out: usize) -> Vec<f32> {
    let mut y = Vec::with_capacity(n * out);
    for _ in 0..n {
        y.extend_from_slice(&layer.bias);
    }
    let gemm = |weight: &[f32], y: &mut Vec<f32>| {
        // y += x (n x input) * weight^T (input x out); the transpose is read by stride.
        // SAFETY: x is n*input long, weight out*input, y n*out.
        unsafe {
            matrixmultiply::sgemm(
                n, input, out, 1.0,
                x.as_ptr(), input as isize, 1,
                weight.as_ptr(), 1, input as isize,
                1.0,
                y.as_mut_ptr(), out as isize, 1,
            );
        }
    };
    match &layer.weight.wide {
        Some(w) => gemm(w, &mut y),
        // int8 in memory: widen into one reused buffer per thread (a fresh 2.4 MB buffer per matmul
        // costs more than the widening itself).
        None => SCRATCH.with(|scratch| {
            let mut w = scratch.borrow_mut();
            let m = &layer.weight;
            if w.len() < m.rows * m.cols {
                w.resize(m.rows * m.cols, 0.0);
            }
            for (r, row) in w[..m.rows * m.cols].chunks_exact_mut(m.cols).enumerate() {
                m.row_into(r, row);
            }
            gemm(&w[..m.rows * m.cols], &mut y);
        }),
    }
    y
}

thread_local! {
    static SCRATCH: std::cell::RefCell<Vec<f32>> = const { std::cell::RefCell::new(Vec::new()) };
}

/// Frees this thread's widening buffer (about 2.4 MB); called when the model is freed.
pub fn release_scratch() {
    SCRATCH.with(|s| *s.borrow_mut() = Vec::new());
}

fn normalise(x: &mut [f32], norm: &Norm, h: usize) {
    for row in x.chunks_exact_mut(h) {
        let mean = row.iter().sum::<f32>() / h as f32;
        let variance = row.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / h as f32;
        let scale = 1.0 / (variance + EPS).sqrt();
        for d in 0..h {
            row[d] = (row[d] - mean) * scale * norm.weight[d] + norm.bias[d];
        }
    }
}

fn add(to: &mut [f32], from: &[f32]) {
    for (a, b) in to.iter_mut().zip(from) {
        *a += b;
    }
}

fn softmax(row: &mut [f32]) {
    let max = row.iter().copied().fold(f32::NEG_INFINITY, f32::max);
    let mut sum = 0.0;
    for value in row.iter_mut() {
        *value = (*value - max).exp();
        sum += *value;
    }
    for value in row.iter_mut() {
        *value /= sum;
    }
}

/// x * Phi(x), the error function from Abramowitz and Stegun 7.1.26 (off by under 2e-7).
fn gelu(x: f32) -> f32 {
    let z = (x * std::f32::consts::FRAC_1_SQRT_2).abs();
    let t = 1.0 / (1.0 + 0.327_591_1 * z);
    let poly = t * (0.254_829_6 + t * (-0.284_496_74 + t * (1.421_413_7 + t * (-1.453_152 + t * 1.061_405_4))));
    let erf = 1.0 - poly * (-z * z).exp();
    0.5 * x * (1.0 + if x < 0.0 { -erf } else { erf })
}

