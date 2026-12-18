// SPDX-License-Identifier: GPL-3.0-only
//! Reads the arrays of a NumPy `.npz` file (what `np.savez` writes: a zip of stored, not compressed,
//! `.npy` files, with zip64 fields). Only the two kinds the mood model uses: int8 and float32.
//! Each array is read straight from the file into its final buffer, so loading needs no second copy.

use std::collections::HashMap;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;

use anyhow::{anyhow, bail, Context, Result};

pub enum Data {
    I8(Vec<i8>),
    F32(Vec<f32>),
}

pub struct Array {
    pub shape: Vec<usize>,
    pub data: Data,
}

fn u16_at(b: &[u8], at: usize) -> usize {
    u16::from_le_bytes([b[at], b[at + 1]]) as usize
}

fn u32_at(b: &[u8], at: usize) -> u64 {
    u32::from_le_bytes(b[at..at + 4].try_into().unwrap()) as u64
}

fn u64_at(b: &[u8], at: usize) -> u64 {
    u64::from_le_bytes(b[at..at + 8].try_into().unwrap())
}

struct Entry {
    name: String,
    size: u64,
    local_offset: u64,
}

pub fn read(path: &Path) -> Result<HashMap<String, Array>> {
    let mut file = File::open(path).with_context(|| format!("opening {}", path.display()))?;
    let len = file.metadata()?.len();
    // The end-of-central-directory record is in the last 64 KB (its comment is at most 65,535 bytes).
    let tail_len = len.min(65_557 + 20);
    file.seek(SeekFrom::Start(len - tail_len))?;
    let mut tail = vec![0u8; tail_len as usize];
    file.read_exact(&mut tail)?;
    let eocd = (0..tail.len().saturating_sub(21))
        .rev()
        .find(|&i| tail[i..i + 4] == [0x50, 0x4b, 0x05, 0x06])
        .ok_or_else(|| anyhow!("{} is not a zip file", path.display()))?;
    let mut count = u16_at(&tail, eocd + 10) as u64;
    let mut cd_size = u32_at(&tail, eocd + 12);
    let mut cd_offset = u32_at(&tail, eocd + 16);
    if count == 0xffff || cd_size == 0xffff_ffff || cd_offset == 0xffff_ffff {
        // zip64: a locator just before the record points at the zip64 record.
        if eocd < 20 || tail[eocd - 20..eocd - 16] != [0x50, 0x4b, 0x06, 0x07] {
            bail!("zip64 locator missing");
        }
        let record_at = u64_at(&tail, eocd - 20 + 8);
        file.seek(SeekFrom::Start(record_at))?;
        let mut record = [0u8; 56];
        file.read_exact(&mut record)?;
        if record[..4] != [0x50, 0x4b, 0x06, 0x06] {
            bail!("zip64 record missing");
        }
        count = u64_at(&record, 32);
        cd_size = u64_at(&record, 40);
        cd_offset = u64_at(&record, 48);
    }
    file.seek(SeekFrom::Start(cd_offset))?;
    let mut cd = vec![0u8; cd_size as usize];
    file.read_exact(&mut cd)?;
    let mut entries = Vec::with_capacity(count as usize);
    let mut at = 0usize;
    for _ in 0..count {
        if cd.len() < at + 46 || cd[at..at + 4] != [0x50, 0x4b, 0x01, 0x02] {
            bail!("zip directory is damaged");
        }
        let method = u16_at(&cd, at + 10);
        let mut compressed = u32_at(&cd, at + 20);
        let mut size = u32_at(&cd, at + 24);
        let name_len = u16_at(&cd, at + 28);
        let extra_len = u16_at(&cd, at + 30);
        let comment_len = u16_at(&cd, at + 32);
        let mut local_offset = u32_at(&cd, at + 42);
        let name = String::from_utf8_lossy(&cd[at + 46..at + 46 + name_len]).into_owned();
        let mut extra = &cd[at + 46 + name_len..at + 46 + name_len + extra_len];
        while extra.len() >= 4 {
            let (id, n) = (u16_at(extra, 0), u16_at(extra, 2));
            let body = &extra[4..(4 + n).min(extra.len())];
            if id == 1 {
                let mut p = 0;
                for field in [&mut size, &mut compressed, &mut local_offset] {
                    if *field == 0xffff_ffff && p + 8 <= body.len() {
                        *field = u64_at(body, p);
                        p += 8;
                    }
                }
            }
            extra = &extra[(4 + n).min(extra.len())..];
        }
        if method != 0 || compressed != size {
            bail!("{name} in the model file is compressed; expected np.savez (stored)");
        }
        entries.push(Entry { name, size, local_offset });
        at += 46 + name_len + extra_len + comment_len;
    }
    let mut arrays = HashMap::with_capacity(entries.len());
    for entry in entries {
        file.seek(SeekFrom::Start(entry.local_offset))?;
        let mut local = [0u8; 30];
        file.read_exact(&mut local)?;
        if local[..4] != [0x50, 0x4b, 0x03, 0x04] {
            bail!("zip entry {} is damaged", entry.name);
        }
        let skip = (u16_at(&local, 26) + u16_at(&local, 28)) as i64;
        file.seek(SeekFrom::Current(skip))?;
        let array = read_npy(&mut file, entry.size).with_context(|| format!("array {}", entry.name))?;
        let key = entry.name.strip_suffix(".npy").unwrap_or(&entry.name).to_string();
        arrays.insert(key, array);
    }
    Ok(arrays)
}

/// One `.npy` file of `size` bytes from the current position.
fn read_npy(file: &mut File, size: u64) -> Result<Array> {
    let mut magic = [0u8; 10];
    file.read_exact(&mut magic)?;
    if &magic[..6] != b"\x93NUMPY" {
        bail!("not an npy array");
    }
    let (header_len, prefix) = if magic[6] == 1 {
        (u16_at(&magic, 8), 10)
    } else {
        let mut more = [0u8; 2];
        file.read_exact(&mut more)?;
        (u32::from_le_bytes([magic[8], magic[9], more[0], more[1]]) as usize, 12)
    };
    let mut header = vec![0u8; header_len];
    file.read_exact(&mut header)?;
    let header = String::from_utf8_lossy(&header);
    if header.contains("'fortran_order': True") {
        bail!("fortran-ordered arrays are not supported");
    }
    let descr = header
        .split("'descr':")
        .nth(1)
        .and_then(|s| s.split('\'').nth(1))
        .ok_or_else(|| anyhow!("npy header without descr"))?;
    let shape_text = header
        .split("'shape':")
        .nth(1)
        .and_then(|s| s.split('(').nth(1))
        .and_then(|s| s.split(')').next())
        .ok_or_else(|| anyhow!("npy header without shape"))?;
    let shape: Vec<usize> = shape_text
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.parse::<usize>())
        .collect::<std::result::Result<_, _>>()?;
    let count: usize = shape.iter().product();
    let body = size
        .checked_sub((prefix + header_len) as u64)
        .ok_or_else(|| anyhow!("npy array cut short"))?;
    let data = match descr {
        "|i1" | "<i1" => {
            if body < count as u64 {
                bail!("npy array cut short");
            }
            let mut bytes = vec![0u8; count];
            file.read_exact(&mut bytes)?;
            // u8 -> i8 in place, no copy.
            let mut bytes = std::mem::ManuallyDrop::new(bytes);
            let (ptr, len, cap) = (bytes.as_mut_ptr(), bytes.len(), bytes.capacity());
            // SAFETY: u8 and i8 have the same size and alignment; the original Vec is not dropped.
            Data::I8(unsafe { Vec::from_raw_parts(ptr as *mut i8, len, cap) })
        }
        "<f4" => {
            if body < 4 * count as u64 {
                bail!("npy array cut short");
            }
            let mut bytes = vec![0u8; 4 * count];
            file.read_exact(&mut bytes)?;
            Data::F32(bytes.chunks_exact(4).map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])).collect())
        }
        other => bail!("npy type {other} is not supported"),
    };
    Ok(Array { shape, data })
}
