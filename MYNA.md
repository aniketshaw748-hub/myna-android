# Myna keyboard

This folder is [HeliBoard](https://github.com/HeliBorg/HeliBoard) (GPL-3.0, commit `1063863`, v4.3-beta2) turned into
the Myna app: the keyboard, with Myna's voice typing built in. Everything here is GPL-3.0 like HeliBoard. The speech
model is separate (NVIDIA Open Model License) and is downloaded by the app, not shipped in it.

Source of the app as shipped: https://github.com/aniketshaw748-hub/myna-android (this tree). The speech engine it
links against is the unmodified [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) (MIT), release
0.5.2, commit `af4ea6d`, checked out next to this folder as `../transcribe.cpp`. Bricolage Grotesque is under the
SIL Open Font License.

Third-party pieces added in 2.6.0, and their terms:
- Mood model (`myna/src/main/assets/mood-v1/`, shipped in the APK): a fine-tune of
  [intfloat/multilingual-e5-small](https://huggingface.co/intfloat/multilingual-e5-small) (MIT), with its XLM-RoBERTa
  tokenizer (MIT) pruned; the notice and licence text ship in the APK as `assets/licenses/mood-model-NOTICE.txt`. Trained on
  GoEmotions (Apache-2.0), TweetEval irony (270 messages; Twitter terms, research use), PHINC (CC BY 4.0), CMU Hinglish DoG (CC BY-SA 3.0), Hinglish Everyday Conversations (MIT),
  chat written for Myna and the app's own test sentences; only weights ship, no training text.
- Rust crates in `libmynapolish.so` (`myna/polish/Cargo.toml`): the new `unicode-segmentation` is MIT/Apache-2.0, like
  the crates already there (`anyhow`, `jni`, `log`, `matrixmultiply`, `once_cell`, `regex`, `serde`, `serde_json`,
  `unicode-normalization`, `unicode_categories`).
- Emoji keywords, chat triggers and the tone lexicon (`app/src/main/assets/myna/`): written for Myna (GPL-3.0);
  emoji names follow the Unicode short names (Unicode licence).
- Icons (`ic_myna_*`): drawn for Myna (GPL-3.0).
- GIFs and memes come from [KLIPY](https://klipy.com) at the user's request and are not part of the app. KLIPY's
  required attribution is in the app: the GIF search field's placeholder is "Search KLIPY", and the Meme Finder shows
  "Powered by KLIPY" (GIPHY, the fallback for builds with a GIPHY key, shows "Powered By GIPHY").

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
5. Dictionaries shipped: English (US, UK), Hinglish, and a names add-on (companies, brands, places) that loads next
   to English and Hinglish (`DictionaryFactory.mynaAddOnForHinglish`). All four are Myna's own builds (see
   "Dictionaries" below); English (India) phones get the UK one. The others are a download in Keyboard settings >
   Dictionaries.

## Build

    powershell -ExecutionPolicy Bypass -File build.ps1 assembleRelease                    (phones, arm64)
    powershell -ExecutionPolicy Bypass -File build.ps1 assembleDebug -PmynaEmulator=true  (adds x86_64 for the emulator)

Output: `app/build/outputs/apk/<type>/Myna_<version>-<type>.apk`. Log: `build.log` (UTF-16).
Needs Gradle 9.7.1 (`../_tools/gradle-9.7.1`), NDK 27.1, and `../keystore` + `../secrets.properties` for signing.
The version is in `gradle.properties` (`mynaVersionCode`, `mynaVersionName`). The id `com.aniket.voicebubble` and the
signing key must never change, or phones stop taking updates.

## Dictionaries

`dictionaries/` holds the build of Myna's own dictionaries: the scripts (`scripts/`), the word lists they make
(`wordlists/*.combined.gz`, compiled into `app/src/main/assets/dicts/`), the benchmark scripts (`bench/`) and
`SOURCES.md`, which lists every source with its link and licence and says how to rebuild. In short:

- English (US, and UK spelling for UK and India): HeliBoard's AOSP lists plus words real text uses, every word weighted by how often it is used in
  news/web text (Leipzig Corpora Collection, CC BY 4.0) and film subtitles (HermitDave FrequencyWords from
  OpenSubtitles, CC BY-SA 4.0), next-word pairs from Leipzig.
- Hinglish: only words people really write in Hindi in English letters, each spelling its own word with its own
  frequency, from CMU Hinglish DoG (CC BY-SA 3.0), PHINC and HinGE (CC BY 4.0), Hinglish-TOP (Apache-2.0),
  Dakshina (CC BY-SA 4.0) and Hinglish Everyday Conversations (MIT); English words stay in the English list.
- Names: Wikidata (CC0) and GeoNames (CC BY 4.0), in a middle frequency band so names are offered but do not
  take over autocorrect.

The dictionaries are distributed under CC BY-SA 4.0 (`LICENSE-CC-BY-SA-4.0`). Credit: Leipzig Corpora Collection
(Universität Leipzig), HermitDave/OpenSubtitles, CMU and festvox, LingoIITGN (PHINC, HinGE), Google Research
(Hinglish-TOP, Dakshina), Abhishek Khatri, the Wikidata community, GeoNames, and HeliBoard/AOSP for the base list
and the `dicttool` compiler.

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
  manifest fields `polish_version` and `polish_files`, into `files/polish-v<N>/`. Until they arrive, only the clean-up
  rules below run (`nativeTidy`, log line `tidied N words in M ms (no polish model)`). The log line
  `polished N words in M ms` (tag `VoiceBubble`) shows the model ran.
- Clean-up rules (`tidy.rs`, shared with desktop, since 2026-12-18): doubled words are always left out ("should should
  go" -> "should go"; on-purpose doubles like "had had", "very very", "theek theek" stay); filler "like" is left out
  when Settings > "Leave out filler “like”" is on (`Prefs.leaveOutLike`, key `leave_out_like`, ON by default;
  `Polish.finish` passes it with `nativeSetLeaveOutLike` before every dictation). "I like it" and "looks like" stay.
- Text whose letters are not mostly Latin comes back unchanged (the model is English).

## The mood model (keyboard)

A trained on-device model reads the mood of the sentence being typed for the strip's mood emoji, the strip's meme
and the GIF chip; the hand-written rules (`MynaTone`) are the fallback. It is the meme-intel experiment's winner
(`design/gboard-parity/meme-intel/`: `SUMMARY.md`, `REPORT.md`, `IMPLEMENTATION.md`, `ship/MODEL_CARD.md`): a
fine-tuned multilingual e5-small (English and Hinglish in Latin letters), 10 moods + p(a meme is welcome). On 206
held-out messages: mood macro-F1 0.78 (rules 0.50), "offer a meme" F1 0.85 (rules 0.05), meme result quality nDCG@5
0.50 (rules 0.27).

- **Files**: `myna/src/main/assets/mood-v1/` (29 MB: `meme_mood_e5s_w8.npz` int8 weights, `tokenizer.json`,
  `config.json`, `class_phrases.json`, `sensitive_guard.txt`), byte for byte the files of `meme-intel/ship/`
  (`myna/.gitattributes` keeps git from touching their line endings). Their sizes and SHA-256 are in `Mood.FILES` and
  the model card (checked by `MoodAssetsTest`, and on the phone when they are copied once to `files/mood-v1/`).
- **Engine**: `myna/polish/src/mood/` (its own module; `src/polish/` is not touched): npz reader, the XLM-R Unigram
  tokenizer with SentencePiece's precompiled normaliser, the 12-layer encoder kept int8 in memory (each weight matrix
  widened just before its matmul), mean pooling, the 11-output head. JNI in `src/lib.rs` for `Mood.kt`. Proof:
  `cargo test --release mood -- --nocapture` (in `myna/polish`) matches the 50 golden answers
  (`tests/data/golden_50_w8.jsonl`: token ids exact, logits within 1e-3; measured 6e-6) and 22 harder texts tokenized by
  Python, and prints load time, time per message and memory.
- **Kotlin**: `Mood.kt` (myna: load, read, free, the one-time copy); `MynaMood.kt` (keyboard: one background thread
  `myna-mood`, read once per sentence at a pause and cached, the rules meanwhile, one more strip update when the answer
  arrives, unloaded after 3 idle minutes and on trim-memory; never in password, incognito or no-learning fields; not
  for sentences under 2 words or mostly non-Latin; the model is given `MynaMood.forModel(sentence)`: the keyboard's
  capital on the first word and a closing , . ; : taken off, as the training messages were typed). Settings > Text correction > "Smarter mood reading (on-device
  model)" (`myna_mood_model`, on by default; it says whether the model is ready or not installed).
- **Thresholds** (from `config.json`, pinned by `MynaMoodTest`): sarcasm only at p >= 0.6 (else the second mood);
  a meme offer at p(meme) >= 0.39 (`MynaStripTiming.MODEL_MEME_MIN_CONFIDENCE`, raised by the back-off as before); the
  mood emoji keeps its 0.70 bar on the model's probability. Every other strip rule (pauses, one per sentence, not two
  sentences in a row, back-off, LOCAL/LIVE, the field gates) is unchanged.
- **Sensitive topics**: with the model on, a sentence with a word of `sensitive_guard.txt` (death, hospital, illness,
  money trouble, ...) gets no mood emoji, no meme (not even a stock phrase) and no GIF chip. The bundled list differs
  from `meme-intel`'s first version: "fir" (Hinglish "again") and the bare "passed" were removed on 2026-12-18
  ("passed away" stays); `ship/sensitive_guard.txt` and the model card were updated to match.
- **Search words**: the mood's phrases come from `MynaMemeAngles.CLASS_PHRASES` (= `class_phrases.json`), topics from
  `MynaMemeAngles.TOPICS`: table words only, as before.
- **Updates**: the files ship inside the app (version `Mood.BUNDLED_VERSION`). `MoodUpdate.kt` and a block in
  `Updater.kt` can fetch a newer model (manifest `mood_version` + `mood_files`, like the polish model) but are DORMANT
  (`MoodUpdate.ENABLED = false`) until one is published.
- **Retrain / replace**: rerun the pipeline in `design/gboard-parity/meme-intel/scripts/` (`train_m3.py`,
  `prune_tokenizer.py`, `export_w8.py` writes the npz and the golden answers), copy the new `ship/` files into
  `assets/mood-v<N+1>/`, bump `Mood.BUNDLED_VERSION` and `Mood.FILES`, copy the new golden file to
  `myna/polish/tests/data/`, and update `CLASS_PHRASES` and the thresholds if they changed; `cargo test` and
  `MynaMoodTest` say whether everything agrees. Or publish it with `MoodUpdate` once that is enabled.

## Your words

`Words.clean` spells your words your way in every dictation, before the polish step. The rules are in
`WordFix.kt` (pure Kotlin, tested by `myna/src/test/.../WordFixTest.kt`):

1. a correction learned from your own fixes ("fig ma" is written "Figma"): exact words only;
2. your word itself in other capitals, or heard in pieces ("mule soft");
3. a near-miss by spelling or sound, which is a guess and so is careful: never for a run made only of
   everyday words (the keyboard's dictionary, `KeyboardLink.isWord`), never taking in a neighbour of the
   word it is really about, never changing a number, never for a word of four letters or fewer, and not
   at all when the dictionary cannot be asked.

Before any of that, the speech model itself gets your words: `Session` passes `Words.forEngine` (names
written in letters, the newest 100; `WordFix.forModel`) to `Engine.transcribe`, and `engine_jni.cpp` hands
them to transcribe.cpp as the run's vocabulary. The engine favours a listed word once the model has begun
to write it (its `docs/prompting.md`), so a name the model half-knows comes out whole.

Corrections come from `MynaLearn` (the keyboard watches the box after a dictation, `Corrections.kt` finds
the words you changed) through `Words.learn`: a fix that leads to one of your words is remembered; one
whose heard words are all everyday words only counts from the second time. Changing one of your words
back to what you said switches that change off (a correction, a word put together from pieces or a
near-miss alike) and doubles the fixes it takes to bring it back. Myna for desktop follows the same rules
(`audio_toolkit/text.rs`, `myna/learned.rs`): a change to one side needs the same change, and the same
test, on the other.

The "Learned <word>" chip shows once whenever a fix teaches Myna something: a new word added, or a
correction that comes into use (`Words.Taught.correction`; an everyday-word fix the second time). A fix
that teaches nothing shows nothing. Tapping it takes back exactly that fix (`Words.unlearn`, `Words.drop`).
A fix made just before the keys hide is read once more as they hide, and its chip shows when they come
back within a minute. Debug builds log each step under the tag `MynaLearn`.

    ..\_tools\gradle-9.7.1\bin\gradle.bat :myna:testDebugUnitTest --tests "*WordFixTest*"

## Testing without a microphone

A debug build transcribes `files/test.wav` (16 kHz mono 16-bit) instead of the mic if that file exists
(`myna/src/debug/.../TestAudio.kt`; the release build has an empty stand-in):

    adb push some.wav /data/local/tmp/t.wav
    adb shell run-as com.aniket.voicebubble cp /data/local/tmp/t.wav files/test.wav

## Gboard parity, 2.6.0 (branch `gboard-parity`, December 2026)

Research, Gboard measurements, test results and reviews: `../design/gboard-parity/` (`research/gboard-measured.md`,
`QA-*.md`, `REVIEW-*.md`, `bench/RESULTS-*.md`). What was added, and where it lives:

- **Backspace after an autocorrect** deletes only the space; the typed word is offered in the strip and one tap restores
  and protects it (`InputLogic.java`, the "revert offer"). The old revert is the setting "Backspace reverts autocorrect",
  off by default. Typed `. , ! ?` and closing brackets after an automatic space move before it
  (`myna_punctuation_moves_space`); never in URL, email or password fields, never for `:` `;` quotes or opening brackets.
- **Careful autocorrect** (`MynaCarefulAutocorrect.kt`, `myna_careful_autocorrect`): no correction of hand-capitalised
  words, 2-letter non-words, all-caps targets, words valid in English or the bundled Hinglish dictionary, or when two
  candidates are close; contractions from a built-in table (`MynaContractions.kt`); long single-slip typos corrected.
  Confidence default 0.30 (the benchmark prefers 0.45; see the comment in `Defaults.kt`). An unknown word one slip from
  a common word is learned only when kept on purpose. `MynaTypoCleanup.kt` removes typos the old revert taught, once.
- **Dictation survives the keyboard closing** (`MynaVoice.kt`, `VoicePanel.kt`): only Cancel cancels. The text is typed
  if the same box is still connected, else kept (`MynaPendingDictation.kt`, no-backup storage, memory only in
  incognito) and offered as a chip (`MynaDictationChip.kt`).
- **Geometry and touch areas** to Gboard's measured values (`MynaHitBox.kt`, `MynaGboardDefaults.kt`, `config.xml`,
  layouts): 47dp keys on a 59dp pitch, each key owns half the gap around it, padding strips type the nearest row.
- **Emoji**: `MynaEmojiPanel*` (one scrolling grid, search inside the keyboard through `MynaEmojiSearchRouter`),
  keyword data in `assets/myna/emoji_keywords.txt` and `emoji_chat.txt`, one emoji suggestion in the strip's right slot
  (`MynaEmojiSuggest.kt`), picks learned in `files/myna/emoji_picks.txt`.
- **Learning**: "Bigger likely keys" is on by default with a personal next-letter model (`MynaLetterModel.kt`,
  numbers and hashes only), phrases (`MynaPhrases.kt`), dictations feed the word history (`MynaHistoryFeed.kt`).
  Turning off personalised suggestions clears these.
- **Vault** (`myna/.../Vault*.kt`, `VaultAuth.kt`, `VaultProvider.kt`; keyboard side
  `MynaVault.kt`): pinned pictures, files, text and passwords under `noBackupFilesDir/vault/` (sealed: see below). Passwords are
  AES-256-GCM under an Android Keystore key that needs a fresh unlock (30 s window); they are typed with commitText,
  never through the clipboard, never logged; a box that is not a password field asks first and learns nothing
  afterwards. Pictures and files go in through commitContent, with a clipboard + Share fallback and a plain message
  where the app refuses (`../design/gboard-parity/research/vault-app-acceptance.md`).
  The keyboard's Vault page is design B2 (`../design/gboard-parity/vault-redesign/B2-NOTES.md`): `MynaVaultPage`
  (a 44dp rail that jumps between kinds, a list grouped by kind with sticky headers, the empty state),
  `MynaVaultAdapter` (rows per kind, User / Password targets, the "type it visibly?" question inline under its row),
  `MynaVaultSections` (pure: order by field type, grid spans, rail highlight, bottom-row slide; tested). While the
  clipboard is open the top row's left key is ABC (`MynaAbcKeyDrawable`); the Vault page has no bottom row (it slides
  away with the neighbouring pages), except in HeliBoard's toolbar modes where the top row has no ABC.
- **The app's Vault tab** (2.6.0, `VaultTab.kt` + `VaultDocPage.kt`, `VaultSaveForm.kt`, `VaultBackupUi.kt`,
  `VaultShareActivity.kt`; design and spec `../design/gboard-parity/documents/`): the fifth tab, between Words and
  Settings (VaultActivity and its Settings row are gone; the keyboard's Add / Show / Rename open this tab through
  `VaultTab.start`). Documents, pictures, files, notes and passwords by category (IDs, Education, Money, Health,
  Vehicle, Work, Other; `VaultCategory` guesses from the file name), chips (All, Pinned, each category in use, Passwords),
  search over names and details, a category as a two-column picture grid sorted Recent / Name / Size. Adding: Take a
  photo (system camera writing through `VaultCameraProvider` into one armed file in `cacheDir/vault-in/`, sealed at
  once; that plain file is deleted in every path: Save, Cancel, Back, the Vault locking, the tab done with it, a
  re-created screen (the path is kept in its saved state; with none, the whole folder goes) and every process start),
  Photos (multi-select picker), Files (`ACTION_OPEN_DOCUMENT`, multi), Text or note, Password, From DigiLocker (opens
  `com.digilocker.android` via `<queries>`, else its Play Store page). "Save to Myna Vault" in other apps' share sheets
  (`VaultShareActivity`, image/PDF/office/text types, never zip or XML: those stay with MainActivity's word import,
  `VaultShareRoute`) shows only the save sheet and needs no unlock; Ask before pasting is on by default there, for
  files and shared text alike. Pickers, the share target and the backup dialogs take only another app's `content://`
  URIs (`VaultUris`: never `file://` or Myna's own providers). A document page: pages (a PDF as its pages rendered at
  add time, one page at a time, at most 20 of 1600 px, never on the main thread, never at process start; a PDF that
  can't be rendered is kept and shown by its icon), name, category, date, size, up to 4 details, Pin to keyboard, Ask
  before pasting, Share, Rename, Move, Add a page, Delete. Copying a detail or a note goes through `VaultClip`: marked
  sensitive (`android.content.extra.IS_SENSITIVE`) and with Myna's own marker, kept out of the keyboard's clipboard
  history (which also skips any app's sensitive clip), cleared from the clipboard after 60 s if still there. Every
  text field of the Vault has no suggestions and IME_FLAG_NO_PERSONALIZED_LEARNING (`Ui.quiet`). Pinned documents'
  details are text rows in the keyboard's Vault page (an Aadhaar number with a Masked target).
  **Lock**: the tab opens with VaultAuth (fingerprint or the phone's PIN). `VaultSession` lives in the process, not in
  an Activity: it starts locked in every process and locks on screen off (its own receiver on the application), after
  5 idle minutes (its own timer), when the last Vault screen is destroyed (not on a rotation), and when Myna leaves the
  screen; a picker or camera round trip keeps it open for at most 3 minutes. Locking drops the decrypted thumbnails
  (app and keyboard), the camera cache and unused paste releases. FLAG_SECURE and `setRecentsScreenshotEnabled(false)`
  while the tab shows; every sheet is secure. States: no screen lock, the key gone (Restore a backup / Start with an
  empty Vault), the key or the list can't be had right now (Try again only), locked, empty, loading, no results, too
  large, storage full, 1 / 12 / 200 documents. **Key gone**: decided only on definite evidence (no Keystore key of that
  name, permanently invalidated, the unwrap fails its tag, no `dek.bin` where sealed files are); Restore and Start
  empty never delete anything: the unreadable vault (data, index and copies, `dek.bin`, `dek.alias`) is moved intact to
  `noBackupFilesDir/vault-unreadable-YYYYMMDD-HHMM/`, a fresh vault starts under a new Keystore key (`dek.alias`), the
  passwords on disk come back as "Recovered password", and the copy aside is deleted only from Safety and backup
  ("Delete the old unreadable copy", typed confirmation). `Brand.muted` is now alpha 184 (5.9:1 on oat, was 4.3:1).
- **Vault files at rest** (`VaultStream.kt`, `VaultStore.kt`, `VaultFileKey.kt`): EVERY stored file (pages, texts,
  thumbnails, rendered PDF pages, the index) is AES-256-GCM in 64 KB chunks. Version 2 file = `MYNV` | 2 | chunk size |
  16-byte random salt (25-byte header), each file under its own key HKDF-SHA256(data key, salt, `myna-vault|file|2`);
  version 1 files (`MYNV` | 1 | chunk size | 7-byte nonce prefix, under the data key itself) are still read and move to
  version 2 when rewritten. Chunk i: nonce = the header's 7 bytes after the chunk size | i | final flag; associated
  data = the header, the context (`<id>/p<n>`, `<id>/t`, `<id>/r<n>.<k>`, `index`), i and the final flag: no
  reordering, truncation (also at a chunk edge), repeats or swaps between files; failures throw and return nothing
  unverified. Layout under `noBackupFilesDir/vault/`: `dek.bin` (+ `dek.alias` after a fresh start), `index.bin`
  (+ `.bak`), `data/<id>/p<n>`, `data/<id>/t`, `data/<id>/r<n>.<k>`, `secrets/<id>.bin`. **Keys**: `dek.bin` = a random
  256-bit data key wrapped (AES-GCM) by the AndroidKeyStore key `myna_vault_files_v1` (or the name in `dek.alias`; no
  per-use auth, so pinned documents paste from the keyboard; StrongBox when present, else TEE; unlocked-device-required
  on Android 15+ like the password key); the data key is kept in the process while Myna runs (on 15+ dropped when the
  screen goes off). Passwords keep `myna_vault_v1` (auth-bound, 30 s) and `VaultCrypto` unchanged.
  **Paste gate**: "Ask before pasting" (default on for IDs and for anything that came through Share) is enforced in
  `VaultStore.openForPaste` / `detailForPaste` (keyboard text, details, pictures, files, and VaultProvider): only
  through a `release` of one target of that item (a page, its converted picture, a detail) for ONE open within 60 s,
  made while a VaultAuth unlock is fresh or the tab is open; an unlock or the open tab never opens anything by itself,
  so an app holding an older grant can't re-read a gated file. The keyboard never shows a gated item's picture, words
  or detail values (`thumbForKeyboard` gives none; `Vault.pinned` = `VaultStore.forKeyboard` carries only detail labels
  and the masked Aadhaar form; the keyboard's thumbnail cache never holds one). Ungated items paste as before.
  **Serving**: VaultProvider decrypts into a `createReliablePipe` (no decrypted copy on disk; a failed chunk ends the
  pipe with an error); conversions to PNG/JPEG are done in memory (`/o/<id>.<ext>`). The temp-copy fallback is not
  used. **Migration** (`VaultStore.migrate`, at start on the vault thread, never parsing a PDF there): the plain
  `index.txt` is sealed to `index.bin` (verified, then the old one wiped), then each `files/<id>` is sealed to
  `data/<id>/p0`, verified by decrypting and comparing SHA-256, recorded in the index, and only then wiped; resumable at
  any step; until the index is sealed the new index stays unavailable rather than being rebuilt from the files. Once no
  listed plain file is left, every start sweeps all of the old layout (`files/` with partials and unlisted files,
  `thumbs/`, `out/`, `index.txt` and its `.bak` / `.broken` / `.tmp`) until clean. Each start also removes a killed
  restore's `restore-tmp/` and password files over 10 minutes old that a cleanly read index does not list.
- **Backup** (`VaultBackup.kt`, `VaultBackupUi.kt`): one file `Myna-backup-YYYY-MM-DD.mynabackup` written through
  `ACTION_CREATE_DOCUMENT`. `MYNABAK1` | header length | header lines (`format=1`, `kdf=PBKDF2-HMAC-SHA256`,
  `iterations=600000`, 16-byte `salt`, `chunk`; nothing about the contents: older files also had `created` and counts)
  | body = VaultStream under HKDF-SHA256(PBKDF2(passphrase, salt)) with context `backup|<SHA-256 of the header>`.
  Plaintext: manifest length | manifest (`item\t<index line>`, `blob\t<id>\t<name>\t<size>\t<sha256>`) | every blob
  (pages, renders, thumbnail; a password's value, decrypted with a fresh unlock and sealed here under the passphrase
  key). Everything read from a backup is bounded before use: iterations 100,000..10,000,000 (checked before PBKDF2
  runs), the app's own chunk size, a manifest of at most 8 MB, 1,000 items, 50,000 blobs, pages 25 MB, pictures 16 MB,
  a password 64 KB, 2 GB in all. Back up, the check and the restore run on `Vault.backupWorker`, never on the vault
  thread the keyboard uses. Restore: chunk 0 failing = wrong passphrase; a dry pass checks every tag, the final chunk,
  each blob's SHA-256 and size and the manifest before anything is written; then items are re-sealed under this
  phone's keys into `restore-tmp/`, moved into `data/` and added to the index in one save (after a lost key, into a
  fresh vault, the old one set aside first). Same content (all pages' SHA-256) or the same password (name, username,
  value) is skipped. A newer format is refused politely. The passphrase is never stored; its CharArrays are wiped. A
  failed backup whose half-written file the provider won't delete names it for the user to delete. Reminder card on
  the list: documents and no backup, or 30+ days / 20+ new since; Later hides it 14 days (`vault` shared prefs: dates
  and counts only).
- **What the Vault protects, in plain words** (the "How this is kept safe" sheet says the same): it protects your
  documents from other apps (they get one only when you paste or share it into them; with Ask before pasting, only
  that once), from Google and adb backups (never included), from someone who copies the phone's storage without the
  phone unlocking the key, and a backup file from anyone without your passphrase. It does not protect against someone
  who knows the phone's PIN or uses it unlocked (pinned items without Ask before pasting paste for anyone), root or
  accessibility malware (they see what you see), a switched-on stolen phone with an unlock exploit (the documents' key
  works without a fingerprint and stays in Myna's memory while Myna runs; on 15+ until the screen goes off), or copies
  you share, paste or copy to the clipboard.
- **Icons** (`myna/src/main/res/drawable/ic_myna_*`, `values/attrs_myna_icons.xml`, `themes_myna_icons.xml`,
  `Icons.kt`; design `../design/gboard-parity/icons/picked/`): direction A, ink with one melon detail. Colours come from
  theme attributes, one overlay per look (Oat, Night, Melon for the keyboard looks, AppLight, AppDark); `Icons.get`
  wraps the context in the overlay. Never tint them. HeliBoard's own icons are unchanged.
- **GIFs and memes** (`MynaGif*.kt`, setting `myna_gifs`, OFF by default): the one keyboard feature that uses the
  internet. KLIPY first, GIPHY as fallback (Tenor's API closed on 2026-06-30); keys `KLIPY_KEY` / `GIPHY_KEY` in
  `../secrets.properties`, never in the source (no key: the page says so, nothing is sent). Only a submitted GIF search
  or a tapped GIF chip's fixed keyword is sent; every request needs a tap (`MynaGifGate`); never in incognito,
  password, email, URL or number fields; no ids, no locale, no analytics pings. commitContent `image/gif` else
  clipboard (`MynaGifInsert`, which also reports whether the app kept the GIF in its box: only then is there an Undo),
  recents in `noBackupFilesDir`, previews in `cacheDir/gif`. Research: `../design/gboard-parity/research/gif-services.md`.
- **Top row** (2.6.0 meme round, design `../design/gboard-parity/meme-finder/toprow.png`): menu, Meme Finder,
  Clipboard, Vault, bird (`MynaToolRow`, `MynaTopButton`; `compose` decides per field: no Meme Finder where GIFs are
  not allowed). The menu key shows the row again while suggestions show. The Vault is its own panel
  (`ClipboardHistoryView.vaultMode`, `MynaVaultHeader`: ABC | Vault | bird); the clipboard panel is Text | Shots |
  Dictations (`pagesFor`, `chosenPage`). A password box with passwords still opens on the Vault.
- **Meme Finder** (`MynaMemeFinder*.kt`, design B "Lanes"): one panel for the top-row button, the strip's meme and the
  emoji panel's GIFs tab (it replaced `MynaGifView`). Header: ABC, a mood selector, a box to describe a meme whose
  placeholder is the service's ("Search KLIPY", KLIPY's attribution rule; `Env.searchHint`), typed with the
  keyboard's keys (`MynaEmojiSearch`). With text in the box, up to three angles written on the phone
  (`MynaMemeAngles.derive`: mood, topic words from its tables, taste), one lane each titled with the exact words sent;
  empty box: reaction chips, My taste, Favourites, Recent, Trending. Hold a meme: preview, Send, Save, Less like this.
  (2.6.1 replaced this layout with the mood drop-down and list described below.) Results are always shown in the
  service's order: KLIPY's integration rules forbid re-ordering, filtering or hiding Search/Trending results, so the
  taste only chooses which searches are made and orders the user's own saved memes; "Less like this" lowers a kind in
  the taste and hides nothing.
  States: off (its switch, what it would search), no key, offline, error, no results. Angles are built ONLY from table
  words (`MynaMemeAngles.vocabulary`, tested with names and numbers): a typed word is never sent, except a description
  the user typed into the Meme Finder's own field and submitted.
- **My taste and the library** (`MynaMemeTaste`, `MynaMemeLibrary`): kinds of memes per mood, favourites, recent and
  sent memes with small stored previews (60 memes / 6 MB in `noBackupFilesDir/myna_memes`; taste in
  `files/myna/meme_taste.txt`). Learned only where `MynaMemeFinder.mayLearn` (not incognito, password, no-learning,
  learning off); cleared by "Recent GIFs" and clear learned data.
- **The strip's four layouts** (`MynaStripTiming`, `MynaStripSlots`, `MynaStripMoment`; every threshold a named
  constant with its source in `research/emoji-gif-timing.md`): words / two words + emoji / meme + two words / meme +
  one word + emoji. Pure `decide(moment, history)` with tests; back-off counters in `files/myna/strip_offers.txt`.
  Words are never shrunk: a word that does not fit at full size leaves, the centre one (autocorrection) stays.
- **The strip's meme** (`MynaMemeStrip`, `MynaMemeSlotView`, `MynaMemeTray`, `MynaMemeDock`): tap sends, then
  "Undo"/"Sent" for 3 s; hold raises the dock tray (magnify 1.6x / 1.25x, haptic tick, lift sends, More by lift or
  400 ms dwell, off the pill by 48dp cancels, hold-release-still = tap mode, TalkBack = tap mode). LOCAL by default
  (memes on the phone only, else a "GIF" chip with the search words that loads on a tap); the setting "Suggest new
  memes while I type" (`myna_gif_live`, off) allows one request per sentence after 700 ms, cancelled by typing.
- **2.6.1: the top row's one rule** (`MynaStripMode`, `SuggestionStripView.applyStripMode`): the buttons in an empty
  box (nothing before or after the cursor) and while the menu is open, the words once something is typed, the
  clipboard's toggle while it is open; one animator drives both layers (words = 1 - buttons), a call that does not
  change the mode snaps both to the settled state, the strip shown again decides again, and `dispatchDraw` repairs a
  frame that would draw both (the 2.6.0 overlap: buttons and predictions together after the emoji panel). Tests:
  `MynaStripModeTest`.
- **2.6.1: Meme Finder moods** (design `../design/gboard-parity/meme-finder/v3/`): the mood drop-down lists 12 main
  moods with 48 subcategories in ONE data file, `MynaMemeMoodTable.kt` (the owner's corrections go there); the logic
  is `MynaMemeMoods` (lexicon hits + the mood model's probabilities through each subcategory's class links; a main
  mood scores its best subcategory). Picking a mood shows all its subcategories as a vertical list of lanes (label in
  melon, the words searched as the title), matching ones first, then "Similar moods" (one lane from 2-3 nearest moods,
  "Open <mood>"). The drop-down: "For this message" (detected, the chosen one checked), "All moods", Favourites &
  recent, Trending; two columns when the panel is dragged tall (`MynaEmojiPanel.setTallPanel`: about 520dp, always
  leaving 400dp of the screen to the app, back to normal when the panel closes). "Powered by KLIPY" sits at the right
  of the first lane's label and is pinned at the list's foot while that label is out of view. Requests
  (`MynaMemeLaneLoader`): only lanes on screen or about to be, at most 3 on opening, then one by one after the list
  rests 220 ms, answers in memory per query for 30 minutes (`MynaMemeLaneCache`, 48 queries, no disk), a busy answer
  (403/429/503) stops all further requests quietly. The strip's meme offer searches the best subcategory's first
  phrase (`MynaMemeStrip.withMemeMood`). The phrases are real meme titles, quoted lines and named characters,
  romanised (KLIPY matches words in titles only: `../design/gboard-parity/research/gif-providers-2.md`); a subcategory
  with a desi and a global phrase gets a lane for each, desi first for a Hinglish message (`MynaMemeMoods.hinglish`).
  A "Text memes" lane searches KLIPY's `static-memes/search` for the best desi phrase (PNG pictures, sent through the
  same insert ladder, `MynaGifInsert` now sniffs GIF / PNG / JPEG / WebP). Tests: `MynaMemeMoodsTest` (tree, uniqueness, 53 chat lines),
  `MynaMemeLaneLoaderTest`, `MynaMemeRenderTest` (lists at 411 and 360dp, request counts, busy, drop-down).
- **Stickers** (2.7, `MynaSticker*.kt`; the emoji panel's switch is Emoji | Stickers | GIFs): the page
  (`MynaStickerView`) shows in every plain text box, also with "GIFs and memes" off, and has four sources. *Recent*:
  favourites and sent stickers (`MynaStickerStore`, `noBackupFilesDir/myna_stickers`; cleared with the GIF recents and
  by clear learned data, the stickers he saved stay). *Mine*: his WhatsApp stickers, read in place through a folder
  permission (`MynaStickerActivity` opens Android's picker at WhatsApp's folder, `MynaStickerFolder` keeps only a list
  and asks only for the folder's date when nothing changed, thumbnails at most 60 MB in `cacheDir/sticker/thumbs`), and
  the ones made here. *Memes*: KLIPY's `stickers/search` behind `MynaGif.mayRequest`, lanes in `MynaStickers.LANES`
  (each looked at against the real service), loaded with `MynaMemeLaneLoader`, answers in memory only. *Make*: the
  box's words in six styles, or a photo (`MynaStickerMake`), drawn on the phone.
  **Sending** (`MynaStickerInsert`): `image/webp.wasticker` when the box lists it by name (only then WhatsApp shows a
  sticker), else GIF for an animation that has one, WebP, PNG, clipboard; only into the box that was tapped for.
  `MynaStickerFit` makes the file WhatsApp takes (512x512, 100 KB still, 500 KB / 10 s / 8 ms a frame moving): a file
  that fits goes byte for byte, an animated WebP of 380 px or more only gets a new canvas (`MynaStickerWebp.recanvas`,
  nothing is encoded again), the rest is drawn and encoded (Android has no animated WebP encoder: `MynaStickerWebp.mux`
  writes the container). Debug builds log every commit: `adb logcat -s MynaSticker`. Tests: `MynaStickerTest`,
  `MynaStickerRenderTest` (pages, styles and converted files in `app/build/sticker-renders/`).
- Off-device renders: `MynaMemeRenderTest` writes `app/build/meme-renders/` (top row, Vault header, the four strip
  layouts, chip, Sent, the tray magnified, every Meme Finder state, three looks, 411 and 360 dp).

Unit tests: `:app:testDebugUnitTest` has 18 failures that predate this work (listed in `../HANDOFF.md`);
`:myna:testDebugUnitTest` passes.
