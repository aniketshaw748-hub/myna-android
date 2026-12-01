# Myna keyboard

This folder is [HeliBoard](https://github.com/HeliBorg/HeliBoard) (GPL-3.0, commit `1063863`, v4.3-beta2) turned into
the Myna app: the keyboard, with Myna's voice typing built in. Everything here is GPL-3.0 like HeliBoard. The speech
model is separate (NVIDIA Open Model License) and is downloaded by the app, not shipped in it.

Source of the app as shipped: https://github.com/aniketshaw748-hub/myna-android (this tree). The speech engine it
links against is the unmodified [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) (MIT), release
0.5.2, commit `af4ea6d`, checked out next to this folder as `../transcribe.cpp`. Bricolage Grotesque is under the
SIL Open Font License.

## What is Myna's and what is HeliBoard's

- `app/` is HeliBoard. Myna's changes to it are small and marked with a `// Myna:` comment at each spot
  (`git diff` against the commit above lists them all).
- `app/src/main/java/helium314/keyboard/latin/MynaVoice.kt` is the only place where the keyboard and the speech side
  meet: tap the bird key = talk, long-press = recent dictations.
- `myna/` is the Myna app as a library module (package `com.aniket.voicebubble`): setup, Home, History, Words,
  Settings, the speech engine (JNI to `../transcribe.cpp`), updates, sharing, and the optional floating bird.
  - `Session.kt` is one dictation, used by both the keyboard (`VoicePanel.kt`) and the floating bird (`BubbleService.kt`).
  - `Dictation.kt`, `Engine.kt`, `Updater.kt`, `Layout.kt` belong to the speech work: keep them in step with `../app`.

## What was changed in HeliBoard

1. The bird key: `KeyCode.VOICE_INPUT` opens Myna's voice panel instead of switching to another voice keyboard
   (`LatinIME.onEvent`), `KeyCode.MYNA_RECENT` is its long-press, the voice key is always available
   (`RichInputMethodManager.isShortcutImeReady`) and is pinned beside the suggestions (`ToolbarUtils`).
2. Look: colour sets `myna`, `myna_night`, `myna_melon` (`KeyboardTheme`), rounded keys with borders and Bricolage
   Grotesque by default (`Defaults`, `KeyboardTypeface`), settings screens in Myna's colours (`utils/Theme.kt`).
3. Defaults closer to what people expect from a phone keyboard: emoji key, key vibration, clipboard kept 60 minutes,
   no hint symbols on the keys and no D-pad key on the symbols layout.
4. App shell: Myna's `MainActivity` is the launcher entry and does the setup (HeliBoard's welcome wizard is off, its
   settings open from Myna's Settings). The app is **not** direct-boot aware and `allowBackup` is off: Myna's model,
   history and settings stay in normal app storage, voice history never goes to a cloud backup, and before the first
   unlock Android uses the system keyboard. `SystemBroadcastReceiver` no longer kills the process (it also hosts the
   floating bird).
5. Dictionaries shipped: English (US, UK) and Hinglish. The others are a download in Keyboard settings > Dictionaries.

## Build

    powershell -ExecutionPolicy Bypass -File build.ps1 assembleRelease                    (phones, arm64)
    powershell -ExecutionPolicy Bypass -File build.ps1 assembleDebug -PmynaEmulator=true  (adds x86_64 for the emulator)

Output: `app/build/outputs/apk/<type>/Myna_<version>-<type>.apk`. Log: `build.log` (UTF-16).
Needs Gradle 9.7.1 (`../_tools/gradle-9.7.1`), NDK 27.1, and `../keystore` + `../secrets.properties` for signing.
The version is in `gradle.properties` (`mynaVersionCode`, `mynaVersionName`). The id `com.aniket.voicebubble` and the
signing key must never change, or phones stop taking updates.

## The polish step

After the speech model, a small text model adds punctuation, capitals and paragraph breaks. It never adds, drops or
changes a word. Same model, code and rules as Myna for desktop.

- `myna/polish/` is a Rust crate built into `libmynapolish.so` (`myna/polish/build.ps1`, run first by `build.ps1`;
  needs `cargo` with the targets `aarch64-linux-android` and `x86_64-linux-android`, and the NDK's clang as linker).
  Without Rust on the PC the app still builds, just without this step.
- `myna/polish/src/polish/*.rs` (the model, the tokenizer, the rules) are shared with Myna for desktop and must stay
  byte-identical to that copy: change them there, test there, then copy. `src/lib.rs` is the JNI layer for `Polish.kt`.
- `Polish.kt` loads the model when a dictation starts, runs it in `Session.finish` off the main thread, and unloads it
  two minutes after the last dictation (about 130 MB while loaded).
- The model's three files (`polish.bin`, `vocab.txt`, `polish.json`, 63 MB) are downloaded by `Updater.kt` from the
  manifest fields `polish_version` and `polish_files`, into `files/polish-v<N>/`. Until they arrive, text is typed as
  the speech model wrote it. The log line `polished N words in M ms` (tag `VoiceBubble`) shows it ran.
- Text whose letters are not mostly Latin comes back unchanged (the model is English).

## Testing without a microphone

A debug build transcribes `files/test.wav` (16 kHz mono 16-bit) instead of the mic if that file exists
(`myna/src/debug/.../TestAudio.kt`; the release build has an empty stand-in):

    adb push some.wav /data/local/tmp/t.wav
    adb shell run-as com.aniket.voicebubble cp /data/local/tmp/t.wav files/test.wav
