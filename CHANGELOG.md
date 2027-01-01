# Changelog

This history records public releases and earlier development milestones.

## [1.0.1]

- **Download Maps + microG** opens the signed CustomTTS Setup installer when the Maps client is missing. The standalone Maps APK remains available in the [setup guide](docs/SETUP.md#maps-and-android-auto).
- Existing Maps installations and voice permissions are unchanged.

## [1.0.0]

- Added a first-run link to AniTTS Studio for Windows and a step-by-step [setup guide](docs/SETUP.md).
- Added a private Maps download link when the expected package is absent. Access requires GitHub authorization. The APK contains no Maps software or private login details.

- Added a first-launch choice between Navigation and AI Studio. Navigation never downloads a model.
- Added a Navigation dashboard and voice library to browse, preview, install, resize, update and remove voices in up to four measured sizes. [Voice downloads](docs/voice-library.md#voice-downloads)
- Added resumable, checksummed voice downloads with atomic replacement, and a local publishing tool. No download source is built in yet.
- Added up to four other wordings for common Google Maps instructions, and a Variety setting that decides how many of them take turns. Check distances, lanes and turn order by ear. [Wording and lookup](docs/voice-library.md#wording-and-lookup)
- Added a PC command that records these wordings and adds them to a copy of an existing library.
- Added a separate app ID and signing identity for 1.0. Transfer voices explicitly from v0.9.1. [Install and migrate](docs/SETUP.md)
- Added consent prompts for imported voices and samples, a safety guide and an explicit, revocable client grant tied to the installed signer. Maps access is off by default.
- Added guided on-device generation, verified imports of AniTTS Studio libraries, and an ARM64 libopus decoder. Stock Maps is unsupported. The public release still needs physical vehicle testing.

## [0.9.1] - 2026-12-12

- Added HERE WeGo Japanese, OsmAnd Japanese and custom preparation profiles. Preserved Generic Japanese and v0.9 cache keys. Recognize metric kanji, decimal and full-width variants, immediate turns, chained maneuvers and lane wording.
- Added optional on-device history, an app filter, automatic recording of successful Japanese instructions, repeat preparation, local diagnostics and report export. Reuse matching completed audio when preparing a pack.
- Added review of saved phrases and clips, fully buffered and adaptive playback alongside progressive streaming. Cached clips skip the wait. Fixed speech-cache isolation for nondefault requested pitch.
- Extended the Android client probe with file validation, metadata, playback, errors and cancellation. The [stationary WeGo measurements](docs/archive/V0.9.1-HERE-COMPATIBILITY.md) confirm fast repeated calls. Spatial audibility and general route coverage remain open. No model or default engine changes.

## [0.9.0] - 2026-12-11

### Added

- Add a Navigation page with automatic Japanese voice packs, configurable distance coverage, exact instruction import by language, and preparation of Japanese street names in left and right turn contexts.
- Add opt-in hybrid playback for Fish and Qwen. Match exact prepared speech first, then a recognized Japanese template or compatible cached clauses. Full synthesis uses the original request when composition is unavailable. External TTS requests require individually reviewed named recordings. In-app preview can generate and audition pending clips.
- Add an experimental Fish vocoder CPU arena for the stateful DAC. Matched Galaxy warm synthesis fell from 13.688 to 11.945 s with identical WAVs and about 256 MiB higher peak PSS. [Full-synthesis and vocoder measurements](docs/archive/FISH-VOCODER-V09.md)
- Run preparation in the background, give live TTS priority, and keep completed clips for manual resume. Add separate prepared and learned storage budgets, preparation estimates and per-item time and audio limits.

### Measurements

- A preliminary Galaxy Fish run measured median warm first PCM of 2 ms for exact prepared phrases and 5 ms for fully cached compositions, each over three requests. One probe request spent 13.179 s generating a previously unseen named clause. Automatic readback identified pronunciation concerns in some prepared and generated clips. [Navigation measurements and methods](docs/archive/V0.9-HYBRID-NAVIGATION.md)

### Research

- Add a Fish stateful vocoder profiling probe and a standalone Qwen bounded vocoder replay. Both desktop experiments preserved emitted PCM in the compared fixtures. The standalone Qwen experiment reached its Galaxy process timeout. [Fish vocoder](docs/archive/FISH-VOCODER-V09.md) · [Qwen vocoder replay](docs/archive/QWEN-V09-OVERLAP.md)

## [0.8.0] - 2026-12-09

- Add an experimental Fish slow transformer with shared, bucketed KV state on CPU. It combines with either Fish decoder. On the matched Galaxy stateful-DAC test, warm slow decode fell from 22.265 to 2.480 s and total synthesis from 34.364 to 14.794 s. The paired WAVs were byte-identical.
- Add an experimental Qwen causal stream. On the matched Galaxy app test, warm synthesis fell from 30.681 to 24.114 s and first PCM from 2.955 to 2.242 s. The native test preserved generated acoustic codes. PCM differed slightly with the new chunk boundaries.
- Handle a synthesis worker that exits without a terminal event and a cancellation race at the event queue. Debug-only live traces record stage and callback progress without recording request text or audio.
- Record process CPU time in new benchmark exports. All ten default-mode regression WAVs for the five model packs matched v0.7 byte for byte. [v0.8 benchmark report](docs/archive/V0.8-TRANSFORMER-ACCELERATION.md)

## [0.7.0] - 2026-12-04

### Added

- Experimental stateful Fish S1-mini CPU decoder with persistent attention, causal convolution and overlap state. It uses the installed model and existing reference conditioning, with separate generated-audio and prepared-phrase cache entries. The original decoder is the default.
- Per-graph Fish timings in saved comparisons and repeated warm passes in the Android benchmark harness.

### Verified

- The five default model-pack configurations reproduced all ten cold and warm Galaxy v0.6 WAVs byte for byte.
- On the matched Galaxy navigation benchmark, the stateful decoder reduced warm synthesis from 40.385 to 34.809 s. Warm first PCM increased from 3.405 to 3.649 s. Real short and long acoustic-code replays matched the original decoder within one PCM16 count.
- The ARM64 APK retained the previous release certificate and passed ZIP and ELF alignment checks.

### Research

- Verified strict Hexagon V79 placement for three connected vocoder regions and a statically quantized transformer projection. The tested regions ran slower than CPU. The largest region showed substantial waveform drift. App inference remains on CPU.

[v0.7 measurements and reproduction](docs/archive/V0.7-FISH-ACCELERATION.md)

## [0.6.0] - 2026-12-03

### Added

- Prepare exact Japanese navigation phrases for persistent local replay with the active engine and voice. Uncached requests flow through normal synthesis.
- Optional Pocket Japanese Q8 backbone with BF16 codec using two existing pinned GGUF files. The pack uses independent conditioning and buffered playback.

### Research

- Ran standalone Irodori on Adreno Vulkan. A driver-workaround configuration produced finite audio with higher latency and worse Japanese readback than the CPU comparison.
- Verified strict Hexagon placement for a fixed Irodori DACVAE decoder and a Fish vocoder convolution stage. The Fish stage improved, and the Irodori decoder ran slower.
- Implemented per-layer Fish attention and vocoder state in a standalone decoder replay that preserved real utterance PCM within one count.
- Compared selective Pocket codec precision and progressive schedules. The buffered mixed pack retains the BF16 codec, which had the stronger speaker similarity in the paired tests.

[v0.6 measurements and reproduction](docs/archive/V0.6-HARDWARE-ACCELERATION.md)

## [0.5.0] - 2026-12-02

### Added

- Experimental Pocket Japanese BF16 with a six-layer BF16 backbone and BF16 codec, offered as a separate 236 MB model pack alongside Pocket Q8.
- Separate BF16 reference conditioning and speech cache entries with independent model installation and deletion.
- Japanese comparison presets for short turns, long directions with place names, conversation and expressive speech.
- Saved comparison metrics for model loading, reference conditioning, PCM blocks and estimated playback gaps.

### Changed

- BF16 uses buffered playback on Android. The Galaxy's progressive BF16 trial produced audible-gap risks while CPU generation fell behind playback. Pocket Q8 keeps progressive playback.

### Verified

- Compared Q8 and BF16 on a Galaxy S25 Ultra with full and short Japanese references. Q8 delivered warm first PCM in 333 ms in the matched benchmark. Buffered BF16 took 7.627 s and scored higher on speaker cosine in all four app comparison conditions.
- Verified independent BF16 installation and removal, offline Android TTS, cancellation and saved comparisons. The six Fish, Q8 and Qwen regression WAVs matched their v0.4 counterparts byte for byte.

### Research

- Evaluated Irodori v4.1 Small MeanFlow, Fun-CosyVoice3 and VoxCPM2 as separate experiments.
- Measured persistent Fish DAC attention state and bounded vocoder history in a desktop component probe. The app retains the existing Fish CPU decoder.

[v0.5 comparison methods and results](docs/archive/V0.5-HIGH-QUALITY-ENGINES.md)

## [0.4.0] - 2026-11-30

### Added

- Saved on-device comparisons across installed engines with original reference playback, individual result playback and optional listening ratings.
- Per-clip WAV export and comparison ZIP export with the reference recording, generated WAVs, measurements and ratings.
- Per-pass snapshots of available battery and thermal readings alongside timing, real-time factor and process memory.

### Verified

- All six v0.4 Galaxy comparison WAVs matched their v0.3 counterparts byte for byte. Pocket Q8 reached first PCM in 269 ms on the matched warm app pass. [Galaxy verification](docs/archive/V0.4-VOICE-QUALITY.md)

### Research

- Compared full BF16 and original 24-layer Pocket models on desktop against mobile Q8.
- Measured an experimental split Fish DAC decoder in isolation on the Galaxy. The release uses the existing Fish decoder.
- Screened alternative engines, including Kitten Ternary. The installable model packs remain Fish S1-mini INT8, Pocket Japanese Q8 and Qwen3-TTS 0.6B GGUF. [Alternative engine investigation](docs/VOICE-ENGINE-CANDIDATES.md)

## 0.3.0 development milestone

### Changed

- Enabled progressive Pocket Japanese Q8 playback for single-segment requests. The matched warm Galaxy app pass reached first PCM in 242 ms.
- Preserved PCM parity with whole-utterance decoding in the tested Pocket cases.

### Research

- Added reproducible tests for Pocket prefill, memory and reference-length changes.
- Investigated Fish and Qwen decoder costs and reproduced the Adreno Vulkan failures. CPU remained the inference path. [v0.3 measurements](docs/archive/V0.3-INFERENCE-BENCHMARK.md)

## [0.2.0] - 2026-11-29

### Added

- Published the first ARM64 Android release.
- Added experimental Pocket Japanese Q8 and Qwen3-TTS 0.6B Base GGUF beside Fish S1-mini INT8.
- Added independently installable model packs, per-engine voice conditioning, cold and warm comparisons, and an external Android TTS client probe.
- Included local voice creation, profile import and export, preview playback and WAV export. [v0.2.0 release](https://github.com/Noah-DxD/AniTTS/releases/tag/v0.2.0) · [Baseline tests](docs/BENCHMARKS.md)

## 0.1.0 development milestone

### Added

- Established the Fish S1-mini INT8 CPU baseline with a standalone ARM64 build, local voice conditioning and Android system TTS.
- Set up the model and profile storage layout used by later builds. [Fish inference](docs/INFERENCE.md)

[1.0.0]: https://github.com/Noah-DxD/AniTTS/releases/tag/v1.0.0
[0.9.1]: https://github.com/Noah-DxD/AniTTS/releases/tag/v0.9.1
[0.9.0]: https://github.com/Noah-DxD/AniTTS/releases/tag/v0.9.0
[0.8.0]: https://github.com/Noah-DxD/AniTTS/releases/tag/v0.8.0
[0.7.0]: https://github.com/Noah-DxD/AniTTS/releases/tag/v0.7.0
[0.6.0]: https://github.com/Noah-DxD/AniTTS/releases/tag/v0.6.0
[0.5.0]: https://github.com/Noah-DxD/AniTTS/releases/tag/v0.5.0
[0.4.0]: https://github.com/Noah-DxD/AniTTS/releases/tag/v0.4.0
[0.2.0]: https://github.com/Noah-DxD/AniTTS/releases/tag/v0.2.0
