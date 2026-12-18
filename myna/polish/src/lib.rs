// SPDX-License-Identifier: GPL-3.0-only
//! The phone's doorway to the polish model (see Polish.kt): load it from a folder, polish a
//! text, free it. The model and its rules are in `polish/`, shared with Myna for desktop.
//! Also the keyboard's mood model (see Mood.kt and `mood/`): load, read a message, free.

mod mood;
#[cfg(test)]
mod mood_golden_test;

#[path = "polish/mod.rs"]
#[allow(dead_code)]
mod polish;

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;

use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jfloatArray, jlong, jstring};
use jni::JNIEnv;

use polish::Polisher;

fn text_of(env: &mut JNIEnv, value: &JString) -> Option<String> {
    env.get_string(value).ok().map(Into::into)
}

/// Loads the model from `dir` (polish.bin, vocab.txt, polish.json). Returns a handle, or 0.
#[no_mangle]
pub extern "system" fn Java_com_aniket_voicebubble_Polish_nativeLoad(
    mut env: JNIEnv,
    _this: JObject,
    dir: JString,
) -> jlong {
    let Some(dir) = text_of(&mut env, &dir) else { return 0 };
    match catch_unwind(|| Polisher::load(Path::new(&dir))) {
        Ok(Ok(polisher)) => Box::into_raw(Box::new(polisher)) as jlong,
        _ => 0,
    }
}

/// `text` with punctuation and capitals set and `//` / `*` layout markers. Returns `text`
/// unchanged if anything goes wrong.
#[no_mangle]
pub extern "system" fn Java_com_aniket_voicebubble_Polish_nativeMark(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    text: JString,
) -> jstring {
    let fallback = text.as_raw();
    if handle == 0 {
        return fallback;
    }
    let Some(input) = text_of(&mut env, &text) else { return fallback };
    // SAFETY: the handle came from nativeLoad and Polish.kt frees it only under the same lock
    // that guards this call.
    let polisher = unsafe { &*(handle as *const Polisher) };
    let marked = match catch_unwind(AssertUnwindSafe(|| polisher.mark(&input))) {
        Ok(marked) => marked,
        Err(_) => return fallback,
    };
    env.new_string(marked).map(|s| s.into_raw()).unwrap_or(fallback)
}

#[no_mangle]
pub extern "system" fn Java_com_aniket_voicebubble_Polish_nativeFree(
    _env: JNIEnv,
    _this: JObject,
    handle: jlong,
) {
    if handle != 0 {
        // SAFETY: the handle came from nativeLoad and is freed once (Polish.kt zeroes it).
        drop(unsafe { Box::from_raw(handle as *mut Polisher) });
    }
}

/// Settings: leave out filler "like" (off unless the app says so). Takes effect on the next
/// nativeMark or nativeTidy.
#[no_mangle]
pub extern "system" fn Java_com_aniket_voicebubble_Polish_nativeSetLeaveOutLike(
    _env: JNIEnv,
    _this: JObject,
    on: jboolean,
) {
    polish::set_leave_out_like(on != 0);
}

/// `text` tidied (doubled words; filler "like" when that is on) without the model: for when the
/// polish model's files are not on the phone yet. Returns `text` unchanged if anything goes wrong.
#[no_mangle]
pub extern "system" fn Java_com_aniket_voicebubble_Polish_nativeTidy(
    mut env: JNIEnv,
    _this: JObject,
    text: JString,
) -> jstring {
    let fallback = text.as_raw();
    let Some(input) = text_of(&mut env, &text) else { return fallback };
    // No model is ever loaded into `polish::LOADED` on the phone, so this is the rules alone.
    let tidied = match catch_unwind(AssertUnwindSafe(|| polish::polish(&input))) {
        Ok(tidied) => tidied,
        Err(_) => return fallback,
    };
    env.new_string(tidied).map(|s| s.into_raw()).unwrap_or(fallback)
}

#[cfg(test)]
mod tidy_doorway_tests {
    use super::polish;

    /// What nativeTidy does: the rules alone (no model on the phone), the like-switch obeyed.
    #[test]
    fn tidy_without_the_model_follows_the_switch() {
        let said = "I think we should should go and like the files are are ready";
        polish::set_leave_out_like(false);
        assert_eq!(polish::polish(said), "I think we should go and like the files are ready");
        polish::set_leave_out_like(true);
        assert_eq!(polish::polish(said), "I think we should go and the files are ready");
        assert_eq!(polish::polish("I like it"), "I like it");
        polish::set_leave_out_like(false);
    }
}

/// Loads the mood model from `dir` (meme_mood_e5s_w8.npz, tokenizer.json, config.json). `wide` keeps
/// fp32 weights (faster, about 108 MB) instead of int8 (about 30 MB). Returns a handle, or 0.
#[no_mangle]
pub extern "system" fn Java_com_aniket_voicebubble_Mood_nativeLoad(
    mut env: JNIEnv,
    _this: JObject,
    dir: JString,
    wide: jboolean,
) -> jlong {
    let Some(dir) = text_of(&mut env, &dir) else { return 0 };
    match catch_unwind(|| mood::MoodModel::load(Path::new(&dir), wide != 0)) {
        Ok(Ok(model)) => Box::into_raw(Box::new(model)) as jlong,
        _ => 0,
    }
}

/// 11 numbers for `text`: the 10 mood probabilities (config.json's class order) and p(meme welcome).
/// Null if anything goes wrong.
#[no_mangle]
pub extern "system" fn Java_com_aniket_voicebubble_Mood_nativeRead(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    text: JString,
) -> jfloatArray {
    let null = std::ptr::null_mut();
    if handle == 0 {
        return null;
    }
    let Some(input) = text_of(&mut env, &text) else { return null };
    // SAFETY: the handle came from nativeLoad and Mood.kt frees it only under the lock that guards this call.
    let model = unsafe { &*(handle as *const mood::MoodModel) };
    let Ok(reading) = catch_unwind(AssertUnwindSafe(|| model.read(&input))) else { return null };
    let mut out = [0.0f32; mood::OUTPUTS];
    out[..mood::MOODS].copy_from_slice(&reading.moods);
    out[mood::MOODS] = reading.meme;
    let Ok(array) = env.new_float_array(mood::OUTPUTS as i32) else { return null };
    if env.set_float_array_region(&array, 0, &out).is_err() {
        return null;
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_aniket_voicebubble_Mood_nativeFree(_env: JNIEnv, _this: JObject, handle: jlong) {
    if handle != 0 {
        // SAFETY: the handle came from nativeLoad and is freed once (Mood.kt zeroes it).
        drop(unsafe { Box::from_raw(handle as *mut mood::MoodModel) });
        mood::release_scratch();
    }
}
