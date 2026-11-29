# Native Pocket and Qwen backends

Pocket TTS Japanese Q8 and Qwen3-TTS 0.6B Base GGUF are experimental. Both use codec.cpp v0.1.0 through the same ARM64 JNI bridge and run on the CPU. The package's upstream library set includes a Vulkan library. The app's inference path selects CPU mode.

See the [build guide](../../docs/BUILD.md) for the full runtime-only build. To fetch model files separately for Android directory import, use the following commands. Both downloads verify SHA-256 against the pinned packs.

```sh
pwsh -File experiments/pocket/fetch.ps1 -ModelName pocket
pwsh -File experiments/pocket/fetch.ps1 -ModelName qwen
```

The pack directories are `.work/pocket-model` and `.work/qwen-model`. Pocket uses reference audio at its original amplitude and its model's Japanese text preprocessing and voice conditioning. Qwen uses reference audio and the exact transcript. Its reference-dependent speaker state is cached separately. The app requests 600 ms streaming chunks for Qwen. Fish sampling controls have no direct equivalent in either backend.

The separate native `pocket-probe` accepts a model file, codec file, input directory, output directory, CPU thread count, provider, and optional chunk size. Each row of the input `cases.tsv` contains a case name, a local WAV/TXT reference stem, and the UTF-8 target text. The probe is generated under `.work/pocket-native`. On Windows, the upstream desktop CLI can misread Japanese on legacy process code pages. The Android JNI bridge passes UTF-8 bytes directly.

[Model and runtime provenance](../../THIRD_PARTY_NOTICES.md) · [Galaxy comparison](../../docs/BENCHMARKS.md)
