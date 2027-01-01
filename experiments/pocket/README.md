# Native Pocket and Qwen backends

Pocket TTS Japanese Q8, BF16, Q8 with BF16 codec and Qwen3-TTS 0.6B Base GGUF are experimental. They use codec.cpp v0.1.0 through the same ARM64 JNI bridge and run on the CPU. Pocket Q8 uses progressive output. Packs with the BF16 codec use buffered playback. The package's upstream library set includes a Vulkan library. The app's inference path selects CPU mode.

See the [build guide](../../docs/BUILD.md) for the full runtime-only build. To fetch model files separately for Android directory import, use a command below. Downloads verify size and SHA-256 against the pinned pack manifest.

```sh
pwsh -File experiments/pocket/fetch.ps1 -ModelName pocket
pwsh -File experiments/pocket/fetch.ps1 -ModelName pocket-bf16
pwsh -File experiments/pocket/fetch.ps1 -ModelName pocket-mixed
pwsh -File experiments/pocket/fetch.ps1 -ModelName qwen
```

The pack directories are `.work/pocket-model`, `.work/pocket-bf16-model`, `.work/pocket-mixed-model` and `.work/qwen-model`. The Pocket variants use reference audio at its original amplitude and the model's Japanese text preprocessing and voice conditioning. Qwen uses reference audio and the exact transcript. The app caches reference-dependent state separately for each pack and requests 600 ms streaming chunks for Qwen. Fish sampling controls have no direct equivalent in these backends.

The separate native `pocket-probe` accepts a model file, codec file, input directory, output directory, CPU thread count, provider, and chunk size. The probe is generated under `.work/pocket-native`. Each row of the input `cases.tsv` contains a case name, a local 24 kHz mono WAV reference stem, and the UTF-8 target text. Include the matching transcript as a TXT file for Qwen. On Windows, the upstream desktop CLI can misread Japanese on legacy process code pages. The Android JNI bridge passes UTF-8 bytes directly.

## Compare Pocket decoding on device

The 0.3 development build emits the first four Pocket Mimi frames while generation continues on single-segment requests. It decodes growing causal prefixes and submits only new PCM. Requests with several text segments use the existing segment joins. The Qwen and Fish paths keep their existing behavior. [Galaxy benchmark and limitations](../../docs/archive/V0.3-INFERENCE-BENCHMARK.md)

Stage the two Pocket GGUF files in `model/`, the local TSV and reference WAVs in `inputs/`, and the executable beside its `lib/` directory. Start each pass with an empty output directory to include new reference enrollment. Keep the recordings, generated audio and models outside version control.

```sh
mkdir -p baseline progressive
export LD_LIBRARY_PATH=./lib
./pocket-probe model/pocket-tts-ja-q8_0.gguf model/codec-q8_0-lm-q8_0.gguf inputs baseline 6 cpu 160 - 42 0
./pocket-probe model/pocket-tts-ja-q8_0.gguf model/codec-q8_0-lm-q8_0.gguf inputs progressive 6 cpu 160 - 42 4 multiple
```

`timings.csv` tracks voice enrollment, prompt and prefill, generation wall time, decoding, first PCM, process RSS and estimated playback gaps. Generation wall time includes decoder calls made during the generation loop. Decoder time also includes the final decode. Compare matching WAV hashes to check whether the scheduling changes affect output.

The probe also accepts `hybrid` as the provider to request codec Vulkan with a CPU backbone. To reproduce the reference or memory controls, append `reuse-voice` after `multiple`, or append `no-reuse 512` to cap the backbone microbatch without reusing its voice prefix. These controls run in the standalone probe. [Galaxy results](../../docs/archive/V0.3-INFERENCE-BENCHMARK.md#pocket-reference-and-memory-experiments)

[Model and runtime provenance](../../THIRD_PARTY_NOTICES.md) · [Galaxy comparison](../../docs/BENCHMARKS.md)
