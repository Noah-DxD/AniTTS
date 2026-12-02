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
- Progressive PCM output for single-segment Pocket Japanese Q8 requests.
- Saved cold and warm comparisons with reference and generated audio playback, listening ratings, WAV and ZIP export, and device measurements.

## Engines

| Engine | App languages | Runtime | Pack size | Status |
| --- | --- | --- | ---: | --- |
| Fish Audio S1-mini INT8 | Japanese, English, Dutch | ONNX Runtime CPU | 3.66 GB | Default. Offline Android TTS verified in Japanese on a Galaxy S25 Ultra. |
| Pocket TTS Japanese Q8 | Japanese | codec.cpp CPU | 126 MB | Experimental. Progressive playback is available in the app and worked through an external Android TTS client. |
| Qwen3-TTS 0.6B Base GGUF | Japanese | codec.cpp CPU | 1.06 GB | Experimental. In-app and external Android TTS synthesis completed on the test device. |
| Pocket TTS Japanese BF16 | Japanese | codec.cpp CPU | 236 MB | Experimental in v0.5.0-rc1. Independently installed, with buffered playback. |

All listed engines use CPU inference. The language column describes the app's exposed locales. [Separate model terms and upstream credits](THIRD_PARTY_NOTICES.md)

## Install the app and a model

1. On an **ARM64 device running Android 10 or later**, download `AniTTS-v0.4.0-arm64-v8a.apk` and `SHA256SUMS.txt`. On Windows use `Get-FileHash .\AniTTS-v0.4.0-arm64-v8a.apk -Algorithm SHA256` to compare the hash. On Linux run `sha256sum -c SHA256SUMS.txt` beside both downloaded files. Open the APK on the device or use `adb install -r AniTTS-v0.4.0-arm64-v8a.apk`. [v0.4.0 download](https://github.com/Noah-DxD/AniTTS/releases/tag/v0.4.0)
2. In **Anime Voice → Models**, tap the model name, pick a pack and choose **Download or resume**. Allow room for installation staging and the completed pack. When installation completes, select the engine under **Settings → AI engine**.
3. For an offline install, place the exact files for one pack in a single folder or a flat ZIP. Keep ONNX sidecars beside their graphs. Copy the folder or ZIP to the phone and use **Import local directory** or **Import local ZIP** for that pack. The app checks pinned filenames, sizes and SHA-256 digests. [Fish INT8 files](https://huggingface.co/crobs808/voicex-s1mini-onnx/tree/d4190d8a5741586f4e4253ff358e8d5e90c33bb5/int8) · [Pocket Q8 files](https://huggingface.co/BricksDisplay/Pocket-TTS-ja-GGUF/tree/91b310ef9615d6ae585b38ef67a9e9e9a0f0a42d) · [Qwen GGUF files](https://huggingface.co/BricksDisplay/Qwen3-TTS-12Hz-0.6B-GGUF/tree/9e8a80cfb3b3ecf273e3f4f6ae6f634c88d5787b)

The [model manifests](app/src/main/assets) enumerate the exact files. `pwsh -File tools/fetch-int8.ps1` fetches and verifies the Fish pack into the ignored `.work/model` directory. The [native build guide](experiments/pocket/README.md) includes equivalent commands for both Pocket packs and Qwen.

Android updates require the same signing certificate. Users moving from a development APK signed by a different key should export personal profiles first and keep that APK. Uninstalling clears the app's installed models and local data.

## Create a custom voice

1. Record a clear, single-speaker clip using your own voice or a speaker who has given permission for voice cloning. In **Voices → Create voice**, enter a display name and choose the MP3 or WAV.
2. Enter the exact spoken transcript or use **Load transcript from TXT**. Choose an image you have permission to use if you want a profile picture. Select **Save voice**, then **Activate**.
3. In **Test**, choose the locale, enter new text and tap **Generate and play**. The first request can include model loading and reference conditioning. Select **Save last WAV** after playback to export the result.

Profile ZIPs can contain the source recording, transcript, picture and conditioning data. Share them only with the speaker's permission. App-managed models and profiles are stored locally in Android's no-backup directory.

## Use Android system-wide TTS

Open **Home → Android TTS settings** and select **Anime Voice** as the preferred engine. On Samsung, the system path is usually **Settings → General management → Text-to-speech output → Preferred engine**. In the client app, select its Android or system TTS option and a locale exposed by your active engine. Clients that play their own recordings or use their own speech service must offer Android TTS integration to use Anime Voice.

## Compare installed voices

Open **Test → Benchmark installed engines**, choose a prompt and run the comparison. Each installed engine uses the same active reference and prompt. Open **Review and rate this comparison** for the completed run or **Saved comparisons** to reopen an earlier one.

Play the original reference and the generated clips, then optionally rate speaker resemblance, naturalness, Japanese pronunciation and expression. Each saved result keeps first PCM, total inference time, speed relative to playback, peak process memory, and available battery and thermal readings. v0.5 comparisons also record model load, conditioning, PCM block count and the estimated gap for playback started immediately. Export a single WAV or a ZIP with the original reference, generated WAVs, measurements and ratings through the Android file picker. The ZIP includes private voice material and the prompt. Share it only with permission.

## Galaxy S25 Ultra results

These are the v0.4 development verification results on the Galaxy CPU. The engines used the same Japanese navigation prompt, full reference and seed. Cold opens an unloaded engine and reads saved conditioning. Warm reuses the loaded engine and prepared voice. Both passes bypass cached utterances and fallback. First PCM measures delivery to the synthesis callback. RTF is synthesis time divided by audio duration.

| Engine | Cold / warm first PCM | Cold / warm total | Warm RTF | Peak process PSS |
| --- | ---: | ---: | ---: | ---: |
| Fish S1-mini INT8 | 10.082 / 3.683 s | 49.125 / 42.548 s | 9.96 | 3.10 GiB |
| Pocket Japanese Q8 | 0.603 / 0.269 s | 3.894 / 3.650 s | 0.72 | 0.60 GiB |
| Qwen3-TTS 0.6B GGUF | 7.097 / 2.525 s | 35.013 / 30.586 s | 6.83 | 2.59 GiB |

The six comparison WAVs matched their v0.3 counterparts byte for byte. New voice enrollment adds work, and audible startup also depends on the Android client and device buffering. [v0.4 voice quality and Galaxy verification](docs/V0.4-VOICE-QUALITY.md) · [v0.3 Pocket streaming measurements](docs/V0.3-INFERENCE-BENCHMARK.md) · [Earlier comparisons and test procedure](docs/BENCHMARKS.md)

On the v0.5.0-rc1 Galaxy app comparison, warm navigation first PCM was 333 ms for Pocket Q8 and 7.627 s for buffered BF16. BF16 scored higher on speaker cosine in all four app reference conditions. Q8 remains the low-latency option. [v0.5 measurements and listening method](docs/V0.5-HIGH-QUALITY-ENGINES.md)

## Experimental research

The original 24-layer Pocket model was evaluated on desktop. Fish DAC experiments cover a split decoder on Galaxy and persistent attention state on desktop. Irodori, Fun-CosyVoice3, VoxCPM2 and Kitten Ternary are research candidates. [v0.5 candidate comparisons](docs/V0.5-HIGH-QUALITY-ENGINES.md) · [v0.4 desktop voice quality](docs/V0.4-VOICE-QUALITY.md) · [Fish decoder experiments](docs/FISH-STATEFUL-OPTIMIZATION.md) · [Alternative engines](docs/VOICE-ENGINE-CANDIDATES.md)

## Build from source

Use JDK 17, Android SDK Platform 35, Build Tools 35.0.0 and the included Gradle 8.7 wrapper. Set `ANDROID_HOME` or configure the SDK in Android Studio. A full ARM64 build also needs Android NDK r28b (`28.1.13356709`), PowerShell, Git, curl, tar, and CMake. The native fetch step retrieves pinned code and runtime libraries separately from the models. [Full build, verification and signing steps](docs/BUILD.md)

```sh
./gradlew :app:testDebugUnitTest :benchmark:test :probe:assembleDebug :app:assembleDebugAndroidTest
```

Use `gradlew.bat` on Windows. For local benchmark inputs and the optional tokenizer parity tests, see [benchmark and test instructions](docs/BENCHMARKS.md#reproduce-the-tests).

## Architecture

Android clients bind to `AnimeTtsService`. The shared runtime serializes requests, applies voice preferences, and selects the backend. Fish uses Kotlin prompt assembly and ONNX Runtime graphs. Pocket and Qwen share a native codec.cpp JNI bridge with separate model and reference-conditioning formats. Audio returns as PCM through Android's synthesis callback. Model manifests and import logic live in the storage layer. [Architecture](docs/ARCHITECTURE.md) · [Fish graph and inference details](docs/INFERENCE.md)

## Known limitations

- First generation can take several seconds to start. Fish, Pocket BF16 and Qwen exceeded real-time synthesis on the matched Galaxy tests. Confirm pronunciation and timing on your own device before relying on output for navigation or other time-sensitive prompts.
- Pronunciation, intelligibility, and speaker resemblance vary with the voice, text and backend. The current tests cover a small Japanese prompt set. English and Dutch are exposed by Fish and lack equivalent benchmark coverage here.
- The release targets ARM64. The x86-64 emulator build is for development and provides the Fish backend only.
- GPU and NPU inference are unverified. Broader device coverage and formal human listening tests are still open.

## Roadmap

- Establish repeatable language and pronunciation checks using openly shareable reference material.
- Expand Android device and TTS client coverage, including cancellation and fallback behavior.
- Improve model installation diagnostics and document storage requirements per device.
- Evaluate accelerator feasibility with measured hardware placement and timing before changing the CPU defaults.

## Credits and license

Original AniTTS code uses Apache-2.0. Thanks to Fish Audio and crobs808, the ONNX Runtime and Kotlin teams, Kyutai, takuma104, BricksDisplay, the Qwen team, and the contributors to codec.cpp, llama.cpp and ggml. The models and runtimes retain their own terms and notices. [Changelog](CHANGELOG.md) · [Application license](LICENSE) · [Third-party and model notices](THIRD_PARTY_NOTICES.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)
