// SPDX-License-Identifier: GPL-3.0-only
//! The phone's doorway to the polish model (see Polish.kt): load it from a folder, polish a
//! text, free it. The model and its rules are in `polish/`, shared with Myna for desktop.

#[path = "polish/mod.rs"]
#[allow(dead_code)]
mod polish;

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;

use jni::objects::{JObject, JString};
use jni::sys::{jlong, jstring};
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
