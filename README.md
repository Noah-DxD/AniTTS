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
- A Navigation page for offline voice-pack preparation, exact instruction lists, and opt-in Japanese hybrid playback with Fish or Qwen.
- Optional shared-KV Fish transformer, stateful Fish decoder with a vocoder CPU arena, and causal Qwen stream on CPU.
- Progressive PCM output for single-segment Pocket Japanese Q8 requests.
- Saved cold and warm comparisons with reference and generated audio playback, listening ratings, WAV and ZIP export, and device measurements.

## Engines

| Engine | App languages | Runtime | Pack size | Status |
| --- | --- | --- | ---: | --- |
| Fish Audio S1-mini INT8 | Japanese, English, Dutch | ONNX Runtime CPU | 3.66 GB | Default. Offline Android TTS verified in Japanese on a Galaxy S25 Ultra. |
| Pocket TTS Japanese Q8 | Japanese | codec.cpp CPU | 126 MB | Experimental. Progressive playback is available in the app and worked through an external Android TTS client. |
| Qwen3-TTS 0.6B Base GGUF | Japanese | codec.cpp CPU | 1.06 GB | Experimental. In-app and external Android TTS synthesis completed on the test device. |
| Pocket TTS Japanese BF16 | Japanese | codec.cpp CPU | 236 MB | Experimental selectable engine since v0.5.0. Independently installed, with buffered playback. |
| Pocket Japanese Q8 + BF16 codec | Japanese | codec.cpp CPU | 162 MB | Experimental. Q8 backbone and BF16 codec with buffered playback. |

All listed engines use CPU inference. The language column describes the app's exposed locales. [Separate model terms and upstream credits](THIRD_PARTY_NOTICES.md)

## Install the app and a model

1. On an **ARM64 device running Android 10 or later**, download the ARM64 APK and `SHA256SUMS.txt` from the same GitHub release. For v0.9.0, use `Get-FileHash .\AniTTS-v0.9.0-arm64-v8a.apk -Algorithm SHA256` on Windows to compare the hash. On Linux run `sha256sum -c SHA256SUMS.txt` beside both downloaded files. Open the APK on the device or use `adb install -r AniTTS-v0.9.0-arm64-v8a.apk`. [GitHub downloads](https://github.com/Noah-DxD/AniTTS/releases)
2. In **Anime Voice → Models**, tap the model name, pick a pack and choose **Download or resume**. Allow room for installation staging and the completed pack. When installation completes, select the engine under **Settings → AI engine**.
3. For an offline install, place the exact files for one pack in a single folder or a flat ZIP. Keep ONNX sidecars beside their graphs. Copy the folder or ZIP to the phone and use **Import local directory** or **Import local ZIP** for that pack. The app checks pinned filenames, sizes and SHA-256 digests. [Fish INT8 files](https://huggingface.co/crobs808/voicex-s1mini-onnx/tree/d4190d8a5741586f4e4253ff358e8d5e90c33bb5/int8) · [Pocket Q8 and BF16 files](https://huggingface.co/BricksDisplay/Pocket-TTS-ja-GGUF/tree/91b310ef9615d6ae585b38ef67a9e9e9a0f0a42d) · [Qwen GGUF files](https://huggingface.co/BricksDisplay/Qwen3-TTS-12Hz-0.6B-GGUF/tree/9e8a80cfb3b3ecf273e3f4f6ae6f634c88d5787b)

The [model manifests](app/src/main/assets) enumerate the exact files. `pwsh -File tools/fetch-int8.ps1` fetches and verifies the Fish pack into the ignored `.work/model` directory. The [native build guide](experiments/pocket/README.md) includes equivalent commands for the three Pocket packs and Qwen.

Android updates require the same signing certificate. Users moving from a development APK signed by a different key should export personal profiles first and keep that APK. Uninstalling clears the app's installed models and local data.

## Create a custom voice

1. Record a clear, single-speaker clip using your own voice or a speaker who has given permission for voice cloning. In **Voices → Create voice**, enter a display name and choose the MP3 or WAV.
2. Enter the exact spoken transcript or use **Load transcript from TXT**. Choose an image you have permission to use if you want a profile picture. Select **Save voice**, then **Activate**.
3. In **Test**, choose the locale, enter new text and tap **Generate and play**. The first request can include model loading and reference conditioning. Select **Save last WAV** after playback to export the result.

Profile ZIPs can contain the source recording, transcript, picture and conditioning data. Share them only with the speaker's permission. App-managed models and profiles are stored locally in Android's no-backup directory.

## Use Android system-wide TTS

Open **Home → Android TTS settings** and select **Anime Voice** as the preferred engine. On Samsung, the system path is usually **Settings → General management → Text-to-speech output → Preferred engine**. In the client app, select its Android or system TTS option and a locale exposed by your active engine. Clients that play their own recordings or use their own speech service must offer Android TTS integration to use Anime Voice.

## Try the experimental CPU modes

- Select Fish Audio, then choose **Settings → AI engine → Fish transformer → Shared KV CPU transformer (experimental)**. You can independently select **Fish decoder → Stateful CPU decoder (experimental)**. Both use the installed S1-mini INT8 pack and existing voice conditioning. The matched Japanese benchmarks recommend combining them when total generation time is the priority. [Fish benchmarks and methods](docs/V0.8-TRANSFORMER-ACCELERATION.md)
- With the stateful DAC selected, **Fish vocoder CPU arena (experimental)** trades memory retention for faster synthesis. On the matched Galaxy run, it cut warm synthesis from 13.688 to 11.945 s with identical audio and increased peak PSS by about 256 MiB. [Vocoder timings and memory](docs/FISH-VOCODER-V09.md)
- Select Qwen, then choose **Settings → AI engine → Qwen streaming → Causal CPU stream (experimental)**. It starts decoding after four frames and reduces repeated waveform work later in the request. The original modes are the defaults. Android TTS, previews and comparisons use the selected mode. Prepared phrases and generated audio have separate cache identities for each mode. [Qwen decoder measurements](docs/QWEN-V08-DECODER.md)

## Prepare offline navigation speech

Open **Home → Navigation voices** or **Settings → Navigation voices and cache**. Select the active voice, language, and speech speed. For Japanese, select phrase categories and distance coverage, or import a list of street names for left and right turn contexts. You can also import or enter complete instructions in any language exposed by the selected engine. Prepared speech is scoped to the selected voice, engine, language, speed, and synthesis settings.

Preparation runs locally in the background. Live TTS takes priority, and **Resume preparation** picks up the missing phrases. Prepared audio persists under a configurable 64 MiB default budget. Learned clips use a separate 32 MiB default budget with least-recently-used eviction. Longer items are skipped if they exceed preparation time or audio duration limits and can be retried on resume.

Enable **Hybrid navigation (experimental)** to try compatible Japanese clips with Fish or Qwen. Exact prepared instructions have priority. If a live request needs a pending or unseen name, AniTTS synthesizes the complete request. To hear a proposed clip first, use **Preview named clauses**, then **Review cached names → Listen → Approve clip** when its spoken name and maneuver are correct. Use **Play as Android navigation** and **Play full AI synthesis** to compare paths, and **Save last preview WAV** to keep a local sample. [Navigation guide, budgets, and app compatibility](docs/V0.9-HYBRID-NAVIGATION.md)

## Compare installed voices

Open **Test → Benchmark installed engines**, choose a prompt and run the comparison. Each installed engine uses the same active reference and prompt. Open **Review and rate this comparison** for the completed run or **Saved comparisons** to reopen an earlier one.

Play the original reference and the generated clips, then optionally rate speaker resemblance, naturalness, Japanese pronunciation and expression. Each saved result keeps first PCM, total inference time, speed relative to playback, peak process memory, and available battery and thermal readings. Comparisons also record model load, conditioning, PCM block count and an estimate of whether callbacks can sustain immediate playback. Fish comparisons record the decoder configuration and per-graph timings in the exported manifest. Export a single WAV or a ZIP with the original reference, generated WAVs, measurements and ratings through the Android file picker. The ZIP includes private voice material and the prompt. Share it only with permission.

## Galaxy S25 Ultra results

In the preliminary v0.9 Fish navigation run, warm first PCM was 2 ms median for exact prepared instructions and 5 ms for fully cached compositions over three requests each. Generating one previously unseen named clause took 13.179 s in the preliminary probe. First PCM indicates delivery to the callback. These cache timings apply to prepared audio playback. [v0.9 navigation measurements and method](docs/V0.9-HYBRID-NAVIGATION.md)

The paired v0.8 Japanese navigation comparisons below bypassed generated-audio caching. Warm values are medians of three runs. RTF is synthesis time divided by audio duration.

| Engine and mode | Warm first PCM | Warm synthesis | Warm RTF |
| --- | ---: | ---: | ---: |
| Fish original transformer + stateful DAC | 3.528 s | 34.364 s | 8.04 |
| Fish shared KV + stateful DAC | 2.935 s | 14.794 s | 3.46 |
| Qwen original stream | 2.955 s | 30.681 s | 6.85 |
| Qwen causal stream | 2.242 s | 24.114 s | 5.38 |

The project owner's listening assessment favors Fish for naturalness and Qwen as a second choice. The three Pocket configurations sounded robotic to that listener. This feedback reflects the chosen voices and samples. [Full v0.8 benchmarks and listening context](docs/V0.8-TRANSFORMER-ACCELERATION.md) · [Earlier five-engine measurements](docs/V0.6-HARDWARE-ACCELERATION.md)

## Experimental research

v0.9 adds profiling and standalone replay tools for the Fish vocoder and Qwen waveform tail. The Fish allocator ran successfully in the Android app. The separate Snake rewrite and Qwen bounded vocoder experiments preserved PCM in desktop replay. The standalone Qwen replay reached its process timeout on the Galaxy. [Fish vocoder profile](docs/FISH-VOCODER-V09.md) · [Qwen bounded vocoder experiment](docs/QWEN-V09-OVERLAP.md)

Standalone Galaxy tests verified Hexagon execution for a Fish convolution stage, three larger Fish vocoder regions and a statically quantized Fish transformer projection. The isolated convolution ran faster on HTP. The larger vocoder regions and the projection ran slower than CPU, and the largest vocoder region showed substantial waveform drift. The app's two Fish decoders use CPU inference. [v0.7 Fish HTP tests](docs/FISH-HTP-REGIONS.md) · [v0.6 hardware results](docs/V0.6-HARDWARE-ACCELERATION.md) · [Alternative engine screening](docs/VOICE-ENGINE-CANDIDATES.md)

## Build from source

Use JDK 17, Android SDK Platform 35, Build Tools 35.0.0 and the included Gradle 8.7 wrapper. Set `ANDROID_HOME` or configure the SDK in Android Studio. A full ARM64 build also needs Android NDK r28b (`28.1.13356709`), PowerShell, Git, curl, tar, and CMake. The native fetch step retrieves pinned code and runtime libraries separately from the models. [Full build, verification and signing steps](docs/BUILD.md)

```sh
./gradlew :app:testDebugUnitTest :benchmark:test :probe:assembleDebug :app:assembleDebugAndroidTest
```

Use `gradlew.bat` on Windows. For local benchmark inputs and the optional tokenizer parity tests, see [benchmark and test instructions](docs/BENCHMARKS.md#reproduce-the-tests).

## Architecture

Android clients bind to `AnimeTtsService`. The shared runtime serializes requests, applies voice preferences, and selects the backend. Fish uses Kotlin prompt assembly and ONNX Runtime graphs. Pocket and Qwen share a native codec.cpp JNI bridge with separate model and reference-conditioning formats. Audio returns as PCM through Android's synthesis callback. Model manifests and import logic live in the storage layer. [Architecture](docs/ARCHITECTURE.md) · [Fish graph and inference details](docs/INFERENCE.md)

## Known limitations

- First generation can take several seconds to start. Even the faster Fish and Qwen modes can exhaust buffered PCM on the tested navigation prompts. Confirm pronunciation and timing on your own device before relying on output for navigation or other time-sensitive prompts.
- Japanese hybrid playback uses a limited grammar and a complete buffered instruction. Approval applies to each named recording. Check distances, names, and directions in the stationary preview, including complete phrases.
- Pronunciation, intelligibility, and speaker resemblance vary with the voice, text and backend. The current tests cover a small Japanese prompt set. English and Dutch are exposed by Fish and lack equivalent benchmark coverage here.
- The release targets ARM64. The x86-64 emulator build is for development and provides the Fish backend only.
- Integrated inference uses the CPU. Verified HTP results apply to the standalone test components. Broader device coverage and formal human listening tests are still open.

## Roadmap

- Establish repeatable language and pronunciation checks using openly shareable reference material.
- Expand Android device and TTS client coverage, including cancellation and fallback behavior.
- Improve model installation diagnostics and document storage requirements per device.
- Evaluate accelerator feasibility with measured hardware placement and timing before changing the CPU defaults.

## Credits and license

Original AniTTS code uses Apache-2.0. Thanks to Fish Audio and crobs808, the ONNX Runtime and Kotlin teams, Kyutai, takuma104, BricksDisplay, the Qwen team, and the contributors to codec.cpp, llama.cpp and ggml. The models and runtimes retain their own terms and notices. [Changelog](CHANGELOG.md) · [Application license](LICENSE) · [Third-party and model notices](THIRD_PARTY_NOTICES.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)
