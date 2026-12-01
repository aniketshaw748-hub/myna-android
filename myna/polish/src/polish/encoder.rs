//! The polish model's network: a small BERT encoder with one linear layer on
//! top, run on the CPU. Weights come from `polish.bin` (written by OwnVoice's
//! scripts/polish_export.py, which documents the layout).

use std::collections::HashMap;
use std::fs;
use std::path::Path;

use anyhow::{anyhow, bail, Context, Result};
use serde::Deserialize;

const MAGIC: &[u8; 8] = b"MYNAPOL1";

#[derive(Deserialize)]
struct Header {
    hidden: usize,
    layers: usize,
    heads: usize,
    intermediate: usize,
    max_positions: usize,
    type_vocab: usize,
    labels: usize,
    eps: f32,
    tensors: HashMap<String, TensorInfo>,
}

#[derive(Deserialize)]
struct TensorInfo {
    shape: Vec<usize>,
    offset: usize,
}

struct Linear {
    /// `[out, in]`, row by row.
    weight: Vec<f32>,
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

pub struct Encoder {
    hidden: usize,
    heads: usize,
    intermediate: usize,
    eps: f32,
    pub labels: usize,
    pub max_positions: usize,
    pub type_vocab: usize,
    /// How many word pieces the model knows.
    pub vocab: usize,
    word: Vec<f32>,
    position: Vec<f32>,
    token_type: Vec<f32>,
    embedding_norm: Norm,
    layers: Vec<Layer>,
    classifier: Linear,
}

impl Encoder {
    pub fn load(path: &Path) -> Result<Self> {
        let bytes = fs::read(path).with_context(|| format!("reading {}", path.display()))?;
        if bytes.len() < 12 || &bytes[..8] != MAGIC {
            bail!("{} is not a polish model", path.display());
        }
        let header_len = u32::from_le_bytes(bytes[8..12].try_into().unwrap()) as usize;
        let data_start = 12 + header_len;
        let header: Header = serde_json::from_slice(
            bytes.get(12..data_start).ok_or_else(|| anyhow!("polish model header is cut short"))?,
        )?;
        let data = &bytes[data_start..];
        let tensor = |name: &str, shape: &[usize]| -> Result<Vec<f32>> {
            let info = header
                .tensors
                .get(name)
                .ok_or_else(|| anyhow!("polish model has no tensor {name}"))?;
            if info.shape != shape {
                bail!("polish model tensor {name} is {:?}, expected {shape:?}", info.shape);
            }
            let count: usize = shape.iter().product();
            let raw = data
                .get(info.offset..info.offset + 2 * count)
                .ok_or_else(|| anyhow!("polish model tensor {name} is cut short"))?;
            Ok(raw
                .chunks_exact(2)
                .map(|b| half_to_f32(u16::from_le_bytes([b[0], b[1]])))
                .collect())
        };
        let (h, i) = (header.hidden, header.intermediate);
        let linear = |name: &str, out: usize, input: usize| -> Result<Linear> {
            Ok(Linear {
                weight: tensor(&format!("{name}.w"), &[out, input])?,
                bias: tensor(&format!("{name}.b"), &[out])?,
            })
        };
        let norm = |name: &str| -> Result<Norm> {
            Ok(Norm {
                weight: tensor(&format!("{name}.w"), &[h])?,
                bias: tensor(&format!("{name}.b"), &[h])?,
            })
        };
        let vocab = header
            .tensors
            .get("emb.word")
            .map(|t| t.shape[0])
            .ok_or_else(|| anyhow!("polish model has no word embeddings"))?;
        let mut layers = Vec::with_capacity(header.layers);
        for n in 0..header.layers {
            layers.push(Layer {
                query: linear(&format!("l{n}.q"), h, h)?,
                key: linear(&format!("l{n}.k"), h, h)?,
                value: linear(&format!("l{n}.v"), h, h)?,
                attention_out: linear(&format!("l{n}.o"), h, h)?,
                attention_norm: norm(&format!("l{n}.ln1"))?,
                intermediate: linear(&format!("l{n}.i"), i, h)?,
                out: linear(&format!("l{n}.f"), h, i)?,
                out_norm: norm(&format!("l{n}.ln2"))?,
            });
        }
        if header.heads == 0 || h % header.heads != 0 {
            bail!("polish model: {} heads do not divide {h}", header.heads);
        }
        Ok(Self {
            hidden: h,
            heads: header.heads,
            intermediate: i,
            eps: header.eps,
            labels: header.labels,
            max_positions: header.max_positions,
            type_vocab: header.type_vocab,
            vocab,
            word: tensor("emb.word", &[vocab, h])?,
            position: tensor("emb.pos", &[header.max_positions, h])?,
            token_type: tensor("emb.type", &[header.type_vocab, h])?,
            embedding_norm: norm("emb.ln")?,
            layers,
            classifier: linear("cls", header.labels, h)?,
        })
    }

    /// One row of `labels` scores per input piece. `ids` and `types` have the
    /// same length, at most `max_positions`.
    pub fn logits(&self, ids: &[u32], types: &[u32]) -> Vec<f32> {
        let (n, h) = (ids.len(), self.hidden);
        let mut x = vec![0.0f32; n * h];
        for (t, row) in x.chunks_exact_mut(h).enumerate() {
            let word = &self.word[ids[t] as usize * h..][..h];
            let position = &self.position[t * h..][..h];
            let kind = &self.token_type[types[t] as usize * h..][..h];
            for d in 0..h {
                row[d] = word[d] + position[d] + kind[d];
            }
        }
        self.normalise(&mut x, &self.embedding_norm);
        for layer in &self.layers {
            x = self.layer(layer, x, n);
        }
        apply(&self.classifier, &x, n, h, self.labels)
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
            // scores = Q_head (n x d) * K_head^T (d x n), read in place by stride.
            // SAFETY: every index the strides reach lies inside q, k (n*h long)
            // and scores (n*n long).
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
            // context_head = scores (n x n) * V_head (n x d)
            // SAFETY: as above; context is n*h long and each head writes its own columns.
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
        self.normalise(&mut attended, &layer.attention_norm);

        let mut middle = apply(&layer.intermediate, &attended, n, h, self.intermediate);
        for value in &mut middle {
            *value = gelu(*value);
        }
        let mut out = apply(&layer.out, &middle, n, self.intermediate, h);
        add(&mut out, &attended);
        self.normalise(&mut out, &layer.out_norm);
        out
    }

    fn normalise(&self, x: &mut [f32], norm: &Norm) {
        let h = self.hidden;
        for row in x.chunks_exact_mut(h) {
            let mean = row.iter().sum::<f32>() / h as f32;
            let variance = row.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / h as f32;
            let scale = 1.0 / (variance + self.eps).sqrt();
            for d in 0..h {
                row[d] = (row[d] - mean) * scale * norm.weight[d] + norm.bias[d];
            }
        }
    }
}

/// `x` (n rows of `input`) through a linear layer: n rows of `out`.
fn apply(layer: &Linear, x: &[f32], n: usize, input: usize, out: usize) -> Vec<f32> {
    let mut y = Vec::with_capacity(n * out);
    for _ in 0..n {
        y.extend_from_slice(&layer.bias);
    }
    // y += x (n x input) * weight^T (input x out); the transpose is read by stride.
    // SAFETY: x is n*input long, weight out*input, y n*out.
    unsafe {
        matrixmultiply::sgemm(
            n, input, out, 1.0,
            x.as_ptr(), input as isize, 1,
            layer.weight.as_ptr(), 1, input as isize,
            1.0,
            y.as_mut_ptr(), out as isize, 1,
        );
    }
    y
}

fn add(to: &mut [f32], from: &[f32]) {
    for (a, b) in to.iter_mut().zip(from) {
        *a += b;
    }
}

pub fn softmax(row: &mut [f32]) {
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

/// BERT's activation: x * Phi(x), with the error function from Abramowitz and
/// Stegun 7.1.26 (off by under 2e-7).
fn gelu(x: f32) -> f32 {
    let z = (x * std::f32::consts::FRAC_1_SQRT_2).abs();
    let t = 1.0 / (1.0 + 0.327_591_1 * z);
    let poly = t * (0.254_829_6 + t * (-0.284_496_74 + t * (1.421_413_7 + t * (-1.453_152 + t * 1.061_405_4))));
    let erf = 1.0 - poly * (-z * z).exp();
    0.5 * x * (1.0 + if x < 0.0 { -erf } else { erf })
}

/// IEEE 754 half precision to single.
fn half_to_f32(bits: u16) -> f32 {
    let sign = if bits & 0x8000 != 0 { -1.0f32 } else { 1.0 };
    let exponent = ((bits >> 10) & 0x1f) as i32;
    let fraction = (bits & 0x3ff) as f32;
    let value = match exponent {
        0 => fraction * 2f32.powi(-24),
        31 => {
            if fraction == 0.0 {
                f32::INFINITY
            } else {
                f32::NAN
            }
        }
        _ => (1.0 + fraction / 1024.0) * 2f32.powi(exponent - 15),
    };
    sign * value
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn half_precision_decodes() {
        assert_eq!(half_to_f32(0x3c00), 1.0);
        assert_eq!(half_to_f32(0xc000), -2.0);
        assert_eq!(half_to_f32(0x3555), 0.333_251_95);
        assert_eq!(half_to_f32(0x0001), 2f32.powi(-24));
        assert_eq!(half_to_f32(0x0000), 0.0);
    }

    #[test]
    fn gelu_matches_known_values() {
        assert!((gelu(1.0) - 0.841_345).abs() < 1e-5);
        assert!((gelu(-1.0) + 0.158_655).abs() < 1e-5);
        assert_eq!(gelu(0.0), 0.0);
    }
}
