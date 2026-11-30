# Fish Audio incremental decoder investigation

The Galaxy's prior Fish profile spent 11.052 s in four DAC decoder calls, compared with 8.848 s across the autoregressive ONNX graphs. The decoder work increases with each growing prefix. This investigation tests an intermediate step that keeps the attention calculations and bounds only the convolution decoder's input. It also checks whether the original graph can accept a fixed right-padded frame bucket. [Previous Galaxy measurements](FISH-QWEN-OPTIMIZATION.md)

## Split decoder on desktop

The installed ONNX decoder exposes a single `[1, 10, T]` indices input and a mono float output at 44,100 Hz, with 2,048 samples per acoustic frame. Internally, `transpose_43` is `[1, 1024, T]` after codebook reconstruction and the eight-layer attention transformer. The suffix begins at the two quantizer upsampling blocks and ends at the final vocoder convolution. The suffix reads `indices` only through `Shape`, so the test feeds the correct shape and uses the real conditioned latents. Both subgraphs keep the existing external initializer offsets. [Pinned graph contract](graph-contracts.json) · [Pinned DAC source](https://github.com/fishaudio/fish-speech/blob/d3df50503b36314a964f66cac1af1e19e95bcfa3/fish_speech/models/dac/modded_dac.py) · [Pinned quantizer source](https://github.com/fishaudio/fish-speech/blob/d3df50503b36314a964f66cac1af1e19e95bcfa3/fish_speech/models/dac/rvq.py)

The convolution history bound is ten conditioned latent frames for a chunk aligned to an acoustic frame. Starting with sample position zero at the chunk boundary, trace the earliest dependency backward. A left-padded stride-one convolution subtracts `dilation × (kernel − 1)`. For a transposed convolution with stride `s` and kernel `k`, the earliest input contributing to output `n` is `ceil((n − (k − 1)) / s)`. The final kernel subtracts six samples. The four residual stacks each subtract 78 samples at their respective rates before the reversed transposed strides of 2, 4, 8, 8. The first decoder convolution then subtracts six samples at four times the latent rate. The two quantizer upsamplers each have a width-seven depthwise convolution followed backward by a stride-two transposed convolution with kernel two. The earliest dependency maps to latent frame −10. This bound applies to the pinned export and its causal padding.

Windows CPU with ORT 1.27.0 and four threads used the same 8, 28, 68 and 92 emission checkpoints as the original Fish path for a 92-frame utterance. Synthetic inputs used Java `Random(20261130)` with the semantic book in `[0, 4095]` and remaining books in `[0, 1023]`. The profile measured only ORT graph execution. Session loading, host copies and PCM delivery are outside these values.

| Checkpoint | Original full DAC | Split attention plus vocoder | Split vocoder input |
| --- | ---: | ---: | ---: |
| 8 frames | 563.1 ms | 629.5 ms | 8 frames |
| 28 frames | 2,059.2 ms | 1,822.6 ms | 28 frames |
| 68 frames | 4,911.9 ms | 3,187.7 ms | 50 frames |
| 92 frames | 6,557.5 ms | 2,277.3 ms | 34 frames |
| Total | 14,091.7 ms | 7,917.2 ms | 120 vs 196 frames |

The split saved 44% of decoder graph time in this single ordered desktop pass, with a slower first checkpoint. Across 188,416 compared emitted samples, 225 changed by one PCM16 unit and the maximum float difference was `9.09e-7`. The no-history control changed 14,209 of the final 49,152 samples, with a maximum difference of 7,940 PCM16 units. Keep the left context and trim exactly its `2,048 × history` samples before delivery. The probe uses synthetic codes. It does not measure voice quality or end-to-end Android TTS latency. [Validation tool](../tools/fish_dac_validation.py) · [Portable graph probe](../tools/benchmark-common/FishDacValidation.java)

### Reproduce the probe

Install desktop `onnx` and use the matching desktop ONNX Runtime JAR with Java 17. Run from the repository root with the installed model files. The tool uses a hard link to the unchanged weight sidecar when supported and otherwise makes a private local file copy. It accepts a fresh output directory and writes the derived graphs and CSV there. Use an ignored directory.

```powershell
python tools/fish_dac_validation.py .work/model .work/fish-dac-validation --ort-jar path/to/onnxruntime-1.27.0.jar
```

The optional Android instrumentation mode uses the same code and checkpoints without the fixed-bucket and no-history controls. To extract only `head.onnx` and `tail.onnx`, run `python tools/fish_dac_validation.py .work/model .work/fish-dac-validation --prepare-only`. Stage these two graph files by USB to the app's `files/benchmark-input/fish-dac/` directory. The mode links the existing weight sidecar into a private temporary directory. When Android denies a hard link it makes a temporary on-device copy of about 780 MB. The test removes its copy or link afterward. The installed models and selected engine are outside the test directory. The signed instrumentation APK must match the app build.

```sh
adb shell run-as dev.animetts mkdir -p files/benchmark-input/fish-dac
adb push .work/fish-dac-validation/head.onnx /data/local/tmp/animetts-fish-head.onnx
adb push .work/fish-dac-validation/tail.onnx /data/local/tmp/animetts-fish-tail.onnx
adb shell 'cat /data/local/tmp/animetts-fish-head.onnx | run-as dev.animetts tee files/benchmark-input/fish-dac/head.onnx >/dev/null'
adb shell 'cat /data/local/tmp/animetts-fish-tail.onnx | run-as dev.animetts tee files/benchmark-input/fish-dac/tail.onnx >/dev/null'
adb shell rm /data/local/tmp/animetts-fish-head.onnx /data/local/tmp/animetts-fish-tail.onnx
adb shell am instrument -w -r -e mode fish-dac -e threads 4 dev.animetts.test/dev.animetts.test.MatrixInstrumentation
```

The result reports individual stage timings and sampled process PSS. Each arm opens its own sessions and first PCM here means the first computed and compared block. The arms run in original-then-split order in the same Android process. Warm page cache and process memory retention can affect that comparison. End-to-end verification uses identical reference audio, a fixed sampling seed and the same navigation prompts, followed by a local readback and audition. Check sample counts, callback gaps, model-open time, peak PSS, USB power state and thermal status. [Android instrumentation](../app/src/androidTest/java/dev/animetts/test/FishDacInstrumentation.kt)

### Galaxy S25 Ultra component results

ONNX Runtime CPU with four threads ran the same synthetic codes, graph weights, and 8, 28, 68, and 92 frame checkpoints. This was one ordered run. Android denied the hard link, so the test used its temporary private sidecar copy.

| Measurement | Current full decoder | Split attention and bounded vocoder |
| --- | ---: | ---: |
| First checkpoint, graph time | 0.546 s | 0.626 s |
| First PCM computation, including session opening | 2.151 s | 2.581 s |
| Sum of graph runs | 13.622 s | 9.016 s |
| Total, including sessions and comparison | 15.386 s | 11.069 s |
| Peak sampled process PSS | 1.42 GiB | 1.11 GiB |

The split reduced total probe time by 28.1%. It produced all 188,416 samples, with 254 samples differing by one PCM16 count and maximum float error of `1.15e-6`. Both methods computed the first block from the same eight frames. Thermal status was 0 before and after the test. The separate weight copy, fixed test order, and synthetic inputs affect interpretation of the runtime and memory measurements. The production Fish decoder stays on its original CPU graph because the first block regressed, and actual utterance parity and model installation for the split are pending.

## Stateful attention and vocoder

The DAC attention uses eight layers, 16 heads per layer and head width 64. Its causal window is 128 acoustic positions. The upstream transformer has a KV cache helper, but the exported ONNX graph always creates positions and masks from its current input tensor length. Use absolute RoPE positions, carry each layer's K and V across chunks, and let queries see only valid slots inside their causal window. Keep the most recent 128 positions for the next chunk. A fixed FP32 cache has 8 MiB across eight layers. A ring or in-place buffers should avoid copying all 8 MiB at every step. Validate both the ordinary growing prefix and a sequence exceeding 128 frames to cover cache rotation. [Pinned attention and KV cache code](https://github.com/fishaudio/fish-speech/blob/d3df50503b36314a964f66cac1af1e19e95bcfa3/fish_speech/models/dac/modded_dac.py#L68-L170)

The split probe still runs that attention transformer over all available codes. For a stateful path, hold the ten frames of conditioned latent history and calculate the suffix only on the new latents plus history. At end of speech deliver the remaining valid PCM exactly once. The causal transposed convolutions crop their right extension and the test emits the corresponding `2,048 × frames` samples. A further per-layer implementation would keep `(kernel − 1) × dilation` left input samples for ordinary convolutions. For a transposed convolution, preserve the `kernel − stride` output contributions that can overlap the next chunk and apply bias exactly once. Preserve channel normalization, causal crop, residual alignment and sample position. Reset decoder state at utterance and segment boundaries and release it on cancellation.

The slow autoregressive reference cache is a separate optimization. Today a 56-tensor FP32 state uses about 224 KiB per prefix position, with the app's 1,024-position cap allowing about 224 MiB. It is reused only for the same packed reference and requests of at most eight text tokens. ONNX dynamic activation quantization can change results when reference and target are batched differently. Keep a separate exact-reference path keyed by conversion revision, reference content and transcript, dtype and layout. Compare logits, generated acoustic codes and speech when evaluating expanded reuse or reduced precision. A fixed slow-decode KV bucket also needs an explicit valid-position mask and write cursor. Changing the symbolic dimension or padding its current cache with zeros leaves the padded entries visible to attention. [Current cache and request policy](../app/src/main/java/dev/animetts/engine/FishEngine.kt) · [Pinned graph contract](graph-contracts.json)

## Fixed shapes, quantization and Adreno

The desktop 32-frame bucket fixed the input and output lengths. Right-padding an 8- or 28-frame input with either zero or high legal codes preserved the valid prefix to within one PCM16 unit, with peak float error `1.04e-6`. The padded 8-frame call took 1.79–2.02 s, versus 0.56 s for the dynamic graph. This is a compatibility test for a future execution provider. Keep the CPU's dynamic shape for short requests. A fixed provider test should try the convolution suffix first, with separate buckets for typical emission sizes and confirmed on-device node placement. The full fixed graph still requires shape folding for its causal mask and review of unsupported operators. [ORT shape tool](https://onnxruntime.ai/docs/tutorials/mobile/helpers/make-dynamic-shape-fixed.html) · [QNN partitioning and requirements](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md#model-requirements)

Initializer inspection found about 738 MB of FLOAT and 42 MB of BFLOAT16 in the current DAC. The split suffix references about 300 MB of external data. Keep an unmodified float baseline and profile first. For the QNN trial, specialize one suffix graph and test its float path, then consider mixed precision or measured QDQ for supported convolutions. Use representative permitted latent inputs and keep calibration local. Test waveform stability, clipped samples, similarity and Japanese readback before accepting a smaller format. Qualcomm documents Android plugin 2.8 with ORT Android 1.29 and QAIRT 2.52, and the Galaxy's Snapdragon 8 Elite uses HTP V79. This repository's ORT 1.27 baseline remains separate from that candidate. [ORT quantization documentation](https://onnxruntime.ai/docs/performance/model-optimizations/quantization.html) · [QNN Android packages](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md#pre-built-packages) · [Qualcomm platform table](https://docs.qualcomm.com/nav/home/QNN_general_overview.html?product=924033590759186372)

The Adreno OpenCL backend used by ggml supports selected GGUF tensor operations. It cannot be selected as an ORT provider for the existing Fish ONNX. Porting the suffix to OpenCL would require new kernels or a graph runtime with matching convolution, transposed convolution, normalization and padding. A separate QNN GPU suffix test reuses ONNX and can test actual node placement and CPU fallback with less conversion work. The earlier Pocket Vulkan crash provides no performance evidence for Fish. [ggml Adreno OpenCL support](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/OPENCL.md) · [QNN GPU backend](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md#running-a-model-with-qnn-eps-gpu-backend) · [Galaxy hardware investigation](HARDWARE-OPTIMIZATION.md)
