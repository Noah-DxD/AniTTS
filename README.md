# AniTTS 0.10.0 · Android public beta

Play Japanese navigation libraries offline or create speech locally with your own voice. Choose **Navigation** for playback without model weights, or **Studio** for on-device generation and Android system TTS.

**[Installation and setup guide](docs/PUBLIC-BETA.md)** · [Android releases](https://github.com/Noah-DxD/AniTTS/releases) · [AniTTS Studio for Windows](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0) · [Roadmap](ROADMAP.md)

> **Experimental navigation.** The public beta has not been verified in a car. Speech can be late, incorrect or absent. Follow signs, traffic laws and actual conditions. Configure and review the voice while parked. Stock Google Maps cannot use these libraries. The separate compatible client is not included.

### Get started

1. Install **AniTTS Beta** on an ARM64 phone with Android 10 or later. This separate package can coexist with public v0.9.1. It starts with its own data. [Moving an existing profile](docs/PUBLIC-BETA.md#moving-from-an-earlier-version)
2. To use a Windows export, choose **Set up Navigation → Voices → Add from a file**. Install your trusted .anv and play a sample on Home. No voice library or AI weights are bundled.
3. To make a voice on the phone, choose **Open Studio**. Install Fish, create a voice with permission, then choose **Studio → Make a navigation voice**. Review the recordings before installation.
4. Read [Maps and Android Auto](docs/PUBLIC-BETA.md#maps-and-android-auto) before enabling client access. Keep the client's own fallback voice available.

## Application overview

| Home and Android TTS setup | Model manager | Speech preview |
| --- | --- | --- |
| ![Anime Voice home on a fresh demo installation](docs/screenshots/home.png) | ![Anime Voice model manager before download](docs/screenshots/models.png) | ![Anime Voice Japanese text preview controls](docs/screenshots/test.png) |

Screenshots show an earlier Studio interface on a clean emulator. The beta opens with a mode chooser.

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

1. [Install the ARM64 beta](docs/PUBLIC-BETA.md#install-on-your-phone). Skip model installation if you only play an imported library.
2. In **Studio → Models and downloads**, tap the model name, pick a pack and choose **Download or resume**. Allow room for installation staging and the completed pack. When installation completes, select the engine under **Settings → AI engine**.
3. For an offline install, place the exact files for one pack in a single folder or a flat ZIP. Keep ONNX sidecars beside their graphs. Copy the folder or ZIP to the phone and use **Import local directory** or **Import local ZIP** for that pack. The app checks pinned filenames, sizes and SHA-256 digests. [Fish INT8 files](https://huggingface.co/crobs808/voicex-s1mini-onnx/tree/d4190d8a5741586f4e4253ff358e8d5e90c33bb5/int8) · [Pocket Q8 and BF16 files](https://huggingface.co/BricksDisplay/Pocket-TTS-ja-GGUF/tree/91b310ef9615d6ae585b38ef67a9e9e9a0f0a42d) · [Qwen GGUF files](https://huggingface.co/BricksDisplay/Qwen3-TTS-12Hz-0.6B-GGUF/tree/9e8a80cfb3b3ecf273e3f4f6ae6f634c88d5787b)

The [model manifests](app/src/main/assets) enumerate the exact files. `pwsh -File tools/fetch-int8.ps1` fetches and verifies the Fish pack into the ignored `.work/model` directory. The [native build guide](experiments/pocket/README.md) includes equivalent commands for the three Pocket packs and Qwen.

Keep the original app while migrating. Beta and stable have separate app IDs and signing keys. Some private development builds already register the same navigation provider as the beta. [Compatibility and rollback](docs/PUBLIC-BETA.md#troubleshooting-and-rollback)

## Create a custom voice

1. Record a clear, single-speaker clip using your own voice or a speaker who has given permission for voice cloning. In **Voices → Create voice**, enter a display name and choose the MP3 or WAV.
2. Enter the exact spoken transcript or use **Load transcript from TXT**. Choose an image you have permission to use if you want a profile picture. Select **Save voice**, then **Activate**.
3. In **Studio → Test speech**, choose the locale, enter new text and tap **Generate and play**. The first request can include model loading and reference conditioning. Select **Save last WAV** after playback to export the result.

Profile ZIPs can contain the source recording, transcript, picture and conditioning data. Share them only with the speaker's permission. App-managed models and profiles are stored locally in Android's no-backup directory.

## Use Android system-wide TTS

In Studio mode, open **Home → Android TTS settings** and select **AniTTS Beta** as the preferred engine. On Samsung, the system path is usually **Settings → General management → Text-to-speech output → Preferred engine**. In the client app, select its Android or system TTS option and a locale exposed by your active engine. Clients that play their own recordings or use their own speech service must offer Android TTS integration to use Anime Voice.

## Try the experimental CPU modes

- Select Fish Audio, then choose **Settings → AI engine → Fish transformer → Shared KV CPU transformer (experimental)**. You can independently select **Fish decoder → Stateful CPU decoder (experimental)**. Both use the installed S1-mini INT8 pack and existing voice conditioning. The matched Japanese benchmarks recommend combining them when total generation time is the priority. [Fish benchmarks and methods](docs/V0.8-TRANSFORMER-ACCELERATION.md)
- With the stateful DAC selected, **Fish vocoder CPU arena (experimental)** trades memory retention for faster synthesis. On the matched Galaxy run, it cut warm synthesis from 13.688 to 11.945 s with identical audio and increased peak PSS by about 256 MiB. [Vocoder timings and memory](docs/FISH-VOCODER-V09.md)
- Select Qwen, then choose **Settings → AI engine → Qwen streaming → Causal CPU stream (experimental)**. It starts decoding after four frames and reduces repeated waveform work later in the request. The original modes are the defaults. Android TTS, previews and comparisons use the selected mode. Prepared phrases and generated audio have separate cache identities for each mode. [Qwen decoder measurements](docs/QWEN-V08-DECODER.md)

## Prepare offline navigation speech

In Studio mode, open **Studio → Prepare navigation audio** or **Settings → Navigation voices and cache**. Select the active voice, language, and speech speed. For Japanese, select phrase categories and distance coverage, or import a list of street names for left and right turn contexts. You can also import or enter complete instructions in any language exposed by the selected engine. Prepared speech is scoped to the selected voice, engine, language, speed, and synthesis settings.

Preparation runs locally in the background. Live TTS takes priority, and **Resume preparation** picks up the missing phrases. Prepared audio uses available space with a 64 MiB reserve. For large libraries and long instructions, use [PC generation and checked import](docs/voice-library.md). Learned clips use a separate 32 MiB default budget with least-recently-used eviction. Longer items are skipped if they exceed preparation time or audio duration limits and can be retried on resume.

Enable **Hybrid navigation (experimental)** to try compatible Japanese clips with Fish or Qwen. Exact prepared instructions have priority. If a live request needs a pending or unseen name, AniTTS synthesizes the complete request. To hear a proposed clip first, use **Preview named clauses**, then **Review cached names → Listen → Approve clip** when its spoken name and maneuver are correct. Use **Play as Android navigation** and **Play full AI synthesis** to compare paths, and **Save last preview WAV** to keep a local sample. [Navigation guide, budgets, and app compatibility](docs/V0.9-HYBRID-NAVIGATION.md)

### Set up HERE WeGo

1. Select Fish and your voice. Choose your transformer and decoder settings **before** preparing audio. For the faster tested CPU path use shared KV, stateful DAC and the optional vocoder arena. Those settings consume additional memory and are experimental.
2. In **Studio → Prepare navigation audio**, choose **HERE WeGo Japanese**, Essential coverage and **Generate selected categories**. Match WeGo’s speech rate. Enable hybrid navigation if you also want conservative number-format matching and reviewed joins. Generic Japanese, a small OsmAnd pack and custom imported instructions remain available.
3. Use **Review prepared pack** to listen to saved phrases and clips. Check each distance and maneuver. In WeGo select Japanese under **Settings → Voice options**. Leave **3D spatial audio** off if guidance is silent. Long-press the route start arrow for a stationary test.
4. Optionally open **Learning and request history**. Enable local text history and automatic learning to retain successful new Japanese recordings. Use the HERE-only filter to review misses, listen to complete recordings and prepare selected or repeated requests. Switch off logging when finished. Instructions and times can disclose your location. History, exported reports, preparation plans and cached audio have separate lifetimes.
5. In **Settings → Playback**, choose progressive for the earliest uncached PCM, fully buffered to avoid inference gaps, or adaptive to hold slow speech until complete. Cached hits start immediately in every mode. A long buffer can make an instruction arrive too late. Keep the optional fallback deadline in mind.

Two repeated WeGo requests reached the Android callback in 12 ms each in a stationary simulation. One required explicit preparation after the first attempt was cancelled. A two-request replay cannot establish route coverage. Uncached Fish remains slower than real time. [Galaxy tests and limitations](docs/V0.9.1-HERE-COMPATIBILITY.md) · [Japanese patterns](docs/HERE-PATTERNS.md) · [Local corpus tool and sources](docs/HERE-SOURCES.md)

## Google Maps integration

With an existing compatible client, use Japanese guidance at normal speed and approve the trusted client from **Navigation → Home → Maps integration**. The client can retrieve matching recordings while Navigation is active. Revoke access on Home. Unmatched instructions use the client’s fallback. Neither the APK nor the Windows generator modifies stock Maps.

The Galaxy A54 and unrooted S25 Ultra research runs used a separate client and simulated routes. The desktop head unit demonstrated Android Auto playback in that setup. A tester confirmed that the private build played a custom AniTTS voice through car speakers over wired Android Auto. See the [physical test status](ROADMAP.md#physical-android-auto) for outstanding checks. [Setup, privacy and limitations](docs/PUBLIC-BETA.md#maps-and-android-auto) · [Library format](docs/voice-library.md)

## Compare installed voices

Open **Studio → Test speech → Benchmark installed engines**, choose a prompt and run the comparison. Each installed engine uses the same active reference and prompt. Open **Review and rate this comparison** for the completed run or **Saved comparisons** to reopen an earlier one.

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
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :benchmark:test :probe:testDebugUnitTest :probe:assembleDebug :app:assembleDebugAndroidTest
python -m unittest discover -s tools -p test_navigation_corpus.py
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

[Navigation milestones and remaining checks](ROADMAP.md). Keep private recordings, real route data, device identifiers, signing material and client software out of source, examples and issue reports.

## Credits and license

Original AniTTS code uses Apache-2.0. Thanks to Fish Audio and crobs808, the ONNX Runtime and Kotlin teams, Kyutai, takuma104, BricksDisplay, the Qwen team, and the contributors to codec.cpp, llama.cpp and ggml. The models and runtimes retain their own terms and notices. [Changelog](CHANGELOG.md) · [Application license](LICENSE) · [Third-party and model notices](THIRD_PARTY_NOTICES.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)
