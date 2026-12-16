# Pumpkin E88M W8

Gradle runs `python native/pumpkin-jni/prepare.py` while building the input
module. It fetches the pinned tokenizer and syllable vocabulary files and
prepares the Flash and Pumpkin Han BPE tables under
`core/input/build/pumpkin-source`. The large ONNX weights are not copied into
the APK. The settings screen downloads either verified weight file on demand.
For an offline build, place each model's `onnx/int8/tokenizer.json` and
`unified_vocab.json` files in the corresponding source folders first. The
script verifies SHA-256 for every source file.

Run `ANDROID_NDK=/path/to/ndk bash native/pumpkin-jni/build.sh` to build
the JNI libraries for both ARM targets. The script uses the repository's
ONNX Runtime headers and link stub. The Android package must ship the
matching runtime from the Microsoft AAR.

LibIME supplies the phrase list and spelling. Pumpkin's choice head scores
up to eight close full-length alternatives with the same syllables and
uses the preceding Han text kept by CjkContext. Unknown tokens skip scoring.
The integration test `LibimeIntegrationTest.pumpkinW8ChangesTheWinnerWithContext`
checks the model with two different contexts, then reuses the first one.
