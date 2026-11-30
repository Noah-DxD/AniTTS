# AniTTS · Anime Voice for Android

Anime Voice is an Android text-to-speech engine that generates speech on the device from text and a reference recording. It runs offline after you install a model and create a voice. This repository contains the application, build tools, and benchmark harnesses. Model downloads are separate.

| Home and Android TTS setup | Model manager | Speech preview |
| --- | --- | --- |
| ![Anime Voice home on a fresh demo installation](docs/screenshots/home.png) | ![Anime Voice model manager before download](docs/screenshots/models.png) | ![Anime Voice Japanese text preview controls](docs/screenshots/test.png) |

Screenshots show a clean Android emulator with the app's example text.

## Features

- Android system TTS service and an in-app speech preview with WAV export.
- Local voice creation from MP3 or WAV and an exact transcript, with optional profile images and ZIP import/export.
- Checksummed, resumable model downloads and offline directory or ZIP import.
- Per-engine voice conditioning, completed-utterance caching, CPU controls and an opt-in offline backup engine.
- Cold and warm on-device benchmarks with first-PCM latency, total time, process memory and local playback.

## Engines

| Engine | App languages | Runtime | Pack size | Status |
| --- | --- | --- | ---: | --- |
| Fish Audio S1-mini INT8 | Japanese, English, Dutch | ONNX Runtime CPU | 3.66 GB | Default. Offline Android TTS verified in Japanese on a Galaxy S25 Ultra. |
| Pocket TTS Japanese Q8 | Japanese | codec.cpp CPU | 126 MB | Experimental. In-app and external Android TTS synthesis completed on the test device. |
| Qwen3-TTS 0.6B Base GGUF | Japanese | codec.cpp CPU | 1.06 GB | Experimental. In-app and external Android TTS synthesis completed on the test device. |

The app uses CPU inference for all three engines. GPU and NPU acceleration have no verified operating path in v0.2.0. The language column describes the app's exposed locales. See the [separate model terms and upstream credits](THIRD_PARTY_NOTICES.md).

## Install the app and a model

1. On an **ARM64 device running Android 10 or later**, get `AniTTS-v0.2.0-arm64-v8a.apk` and `SHA256SUMS.txt` from the GitHub **Releases** tab. Compare the APK hash with the checksum before installing. On Windows use `Get-FileHash .\AniTTS-v0.2.0-arm64-v8a.apk -Algorithm SHA256`. On Linux use `sha256sum -c SHA256SUMS.txt`. Open the APK on the device or use `adb install AniTTS-v0.2.0-arm64-v8a.apk`.
2. In **Anime Voice → Models**, tap the model name, pick a pack and choose **Download or resume**. Allow room for installation staging and the completed pack. When installation completes, select the engine under **Settings → AI engine**.
3. For an offline install, place the exact files for one pack in a single folder or a flat ZIP. Keep ONNX sidecars beside their graphs. Copy the folder or ZIP to the phone and use **Import local directory** or **Import local ZIP** for that pack. The app checks pinned filenames, sizes and SHA-256 digests. [Fish INT8 files](https://huggingface.co/crobs808/voicex-s1mini-onnx/tree/d4190d8a5741586f4e4253ff358e8d5e90c33bb5/int8) · [Pocket Q8 files](https://huggingface.co/BricksDisplay/Pocket-TTS-ja-GGUF/tree/91b310ef9615d6ae585b38ef67a9e9e9a0f0a42d) · [Qwen GGUF files](https://huggingface.co/BricksDisplay/Qwen3-TTS-12Hz-0.6B-GGUF/tree/9e8a80cfb3b3ecf273e3f4f6ae6f634c88d5787b)

The three [model manifests](app/src/main/assets) enumerate the exact files. `pwsh -File tools/fetch-int8.ps1` fetches and verifies the Fish pack into the ignored `.work/model` directory. The [native build guide](experiments/pocket/README.md) includes equivalent commands for Pocket and Qwen.

Android updates require the same signing certificate. Users moving from a development APK signed by a different key should export personal profiles first and keep that APK. Uninstalling clears the app's installed models and local data.

## Create a custom voice

1. Record a clear, single-speaker clip using your own voice or a speaker who has given permission for voice cloning. In **Voices → Create voice**, enter a display name and choose the MP3 or WAV.
2. Enter the exact spoken transcript or use **Load transcript from TXT**. Choose an image you have permission to use if you want a profile picture. Select **Save voice**, then **Activate**.
3. In **Test**, choose the locale, enter new text and tap **Generate and play**. The first request can include model loading and reference conditioning. Select **Save last WAV** after playback to export the result.

Profile ZIPs can contain the source recording, transcript, picture and conditioning data. Share them only with the speaker's permission. App-managed models and profiles are stored locally in Android's no-backup directory.

## Use Android system-wide TTS

Open **Home → Android TTS settings** and select **Anime Voice** as the preferred engine. On Samsung, the system path is usually **Settings → General management → Text-to-speech output → Preferred engine**. In the client app, select its Android or system TTS option and a locale exposed by your active engine. Clients that play their own recordings or use their own speech service must offer Android TTS integration to use Anime Voice.

## Galaxy S25 Ultra results

The v0.4 development branch builds on the verified v0.3 streaming work. The current stable release is v0.2.0. The reports cover desktop model audition, saved listening comparisons, the Galaxy Fish decoder experiment, and Pocket streaming. [v0.4 voice quality report](docs/V0.4-VOICE-QUALITY.md) · [v0.3 inference benchmark](docs/V0.3-INFERENCE-BENCHMARK.md)

These are historical CPU measurements from the development device. The table shows a matched Japanese prompt and one navigation-style reference. Cold starts with an unloaded engine. Warm reuses the loaded engine and prepared voice. Both passes bypass cached utterances and fallback. First PCM measures delivery to the synthesis callback.

| Engine | Cold first PCM | Warm first PCM | Cold total | Warm total | Cold / warm peak PSS |
| --- | ---: | ---: | ---: | ---: | ---: |
| Fish S1-mini INT8 | 10.657 s | 3.192 s | 47.284 s | 41.445 s | 2.95 / 3.05 GiB |
| Pocket Japanese Q8 | 6.391 s | 2.088 s | 6.393 s | 2.090 s | 1.28 / 0.69 GiB |
| Qwen3-TTS 0.6B GGUF | 8.669 s | 4.309 s | 37.609 s | 35.166 s | 2.91 / 2.90 GiB |

Across the two matched profiles, no warm pass reached the two-second first-audio target. Independent Japanese ASR readback found ambiguous turn or distance wording in some outputs. [Full comparison, methodology, and Fish-only checks](docs/BENCHMARKS.md)

## Build from source

Use JDK 17, Android SDK Platform 35, Build Tools 35.0.0 and the included Gradle 8.7 wrapper. Set `ANDROID_HOME` or configure the SDK in Android Studio. A full ARM64 build also needs Android NDK r28b (`28.1.13356709`), PowerShell, Git, curl, tar, and CMake. The native fetch step retrieves pinned code and runtime libraries separately from the models. [Full build, verification and signing steps](docs/BUILD.md)

```sh
./gradlew :app:testDebugUnitTest :benchmark:test :probe:assembleDebug :app:assembleDebugAndroidTest
```

Use `gradlew.bat` on Windows. For local benchmark inputs and the optional tokenizer parity tests, see [benchmark and test instructions](docs/BENCHMARKS.md#reproduce-the-tests).

## Architecture

Android clients bind to `AnimeTtsService`. The shared runtime serializes requests, applies voice preferences, and selects the backend. Fish uses Kotlin prompt assembly and ONNX Runtime graphs. Pocket and Qwen share a native codec.cpp JNI bridge with separate model and reference-conditioning formats. Audio returns as PCM through Android's synthesis callback. Model manifests and import logic live in the storage layer. [Architecture](docs/ARCHITECTURE.md) · [Fish graph and inference details](docs/INFERENCE.md)

## Known limitations

- First generation can take several seconds to start. Fish and Qwen exceeded real-time synthesis on the matched Galaxy tests. Confirm pronunciation and timing on your own device before relying on output for navigation or other time-sensitive prompts.
- Pronunciation, intelligibility, and speaker resemblance vary with the voice, text and backend. The current tests cover a small Japanese prompt set. English and Dutch are exposed by Fish and lack equivalent benchmark coverage here.
- The release targets ARM64. The x86-64 emulator build is for development and provides the Fish backend only.
- GPU/NPU validation, broader device coverage and formal human listening tests are still open.

## Roadmap

- Establish repeatable language and pronunciation checks using openly shareable reference material.
- Expand Android device and TTS client coverage, including cancellation and fallback behavior.
- Improve model installation diagnostics and document storage requirements per device.
- Evaluate accelerator feasibility with measured hardware placement and timing before changing the CPU defaults.

## Credits and license

Original AniTTS code uses Apache-2.0. Thanks to Fish Audio and crobs808, the ONNX Runtime and Kotlin teams, Kyutai, takuma104, BricksDisplay, the Qwen team, and the contributors to codec.cpp, llama.cpp and ggml. The models and runtimes retain their own terms and notices. [Application license](LICENSE) · [Third-party and model notices](THIRD_PARTY_NOTICES.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)
