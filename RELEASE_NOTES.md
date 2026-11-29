# AniTTS v0.2.0

First public source release of Anime Voice for Android. The app runs on ARM64 devices with Android 10 or later.

## Included

- Offline Android system TTS with Fish Audio S1-mini INT8 as the default backend.
- Experimental Japanese Pocket TTS Q8 and Qwen3-TTS 0.6B Base GGUF backends.
- Local voice creation, profile import and export, preview playback, WAV export and model management.
- On-device cold and warm comparisons, plus a desktop Fish benchmark and an independent Android TTS client probe.

## Installation

Download `AniTTS-v0.2.0-arm64-v8a.apk` and `SHA256SUMS.txt`, then verify the APK's SHA-256 before installing. Install a model and add a permitted reference recording using the in-app setup. The APK contains model manifests and inference runtimes. Model files install separately under their upstream terms.

Android requires matching signatures for in-place upgrades. Export your own profiles before switching from a differently signed development APK.

## Limitations

This release uses CPU inference. Galaxy S25 Ultra comparison passes missed the two-second first-PCM target, and Japanese readback returned ambiguous wording on some instructions. Pocket and Qwen are experimental. Performance depends on the device, model, reference and input text.

[Setup and usage](README.md) · [Benchmark details](docs/BENCHMARKS.md) · [Model terms and upstream credits](THIRD_PARTY_NOTICES.md)
