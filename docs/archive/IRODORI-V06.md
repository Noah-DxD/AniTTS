# Irodori Vulkan on Galaxy S25 Ultra

The standalone Irodori build selected the Galaxy's Adreno 830. The default Vulkan path crashed before emitting PCM. A fallback configuration using Vulkan with FP16 and graph fusion disabled produced one finite WAV, but took longer than the previous Galaxy CPU benchmark and lost the navigation wording. AniTTS keeps its current engines.

## Setup

The probe reused the pinned `Irodori-TTS-866M-MF-v4.1-Q8_0.gguf`, cached `reference_02` condition and Japanese navigation sentence from the [v0.5 screening](../IRODORI-EXPERIMENT.md). The benchmark used seed 42, six CPU workers, explicit `Vulkan0`, and six identical input lines in one process. The voice and model were local. USB power was connected. The previously measured CPU baseline uses the same model, condition, prompt, seed and thread count, measured in an earlier session. The Galaxy reported Vulkan 1.3.0, hardware compute support and OpenGL ES 3.2.

## Latency and output

| Configuration | Runtime model load | First PCM | Synthesis time | Audio | RTF | Peak RSS |
|---|---:|---:|---:|---:|---:|---:|
| CPU, prior first request | 0.96 s | 2.110 s | 10.772 s | 4.56 s | 2.36 | 1,443,700 KiB |
| CPU, prior warm request | Same process | 2.817 s | 9.957 s | 4.56 s | 2.18 | Same process |
| Adreno Vulkan, default | 4.50 s | — | Before first PCM, signal 11 | — | — | 1,340,204 KiB |
| Adreno Vulkan, timing enabled | 4.48 s | — | Before first PCM, signal 11 | — | — | 1,342,024 KiB |
| Adreno Vulkan, serialized submissions | 3.95 s | — | 24 s deadline | — | — | — |
| Adreno Vulkan, graph fusion disabled | 1.90 s | — | Non-finite synthesis result | — | — | 1,277,488 KiB |
| Adreno Vulkan, graph fusion and FP16 disabled | 1.90 s | 5.742 s | 11.138 s | 3.92 s | 2.84 | — |

The last row covers one completed request. The 14 s deadline ended the attempt during the next request, leaving warm latency and the end-of-run sensor sample unavailable. The raw output contained exactly 188,160 frames of 48 kHz mono 16-bit PCM. The offline assessment copied that output and closed its open-ended RIFF and data lengths without editing the samples. RTF is synthesis seconds divided by emitted audio seconds. Peak RSS tracks process resident memory, which can undercount GPU allocations. Instrumented and uninstrumented default runs both failed.

The earlier CPU renders preserved the 320 m instruction and right turn in offline SenseVoice transcription. Their speaker cosines against the matching full authorized reference were 0.8511 for the first request and 0.8500 warm. The finite Vulkan render omitted the distance and turn in its transcription and scored 0.5768 with the same WeSpeaker extractor. It did not pass the navigation quality check. The audio and transcription logs remain in the private benchmark directory for manual listening.

## First-request diagnosis

- The instrumented default run logged 17 successful `vkCreateComputePipelines` calls before the loaded-model message, totaling 1.733 s inside that API. The longest were `rms_norm_mul_rope_f32_f32` at 771 ms and `rms_norm_mul_f32` at 676 ms.
- Another 16 calls completed on the first synthesis request, totaling 690 ms, including `rms_norm_f32` at 431 ms. The Q8 matrix-vector pipeline was created in 29 ms. The last logged creation was `matmul_quant_f32_1`. The crash report was unavailable from the shell crash buffer. These timings establish first-use compiler work but do not identify the failing instruction or prove a pipeline-creation failure.
- The finite workaround measured 451 ms for text and duration, 4.280 s for MeanFlow and 6.405 s for DAC decoding. The Irodori path submits those graphs directly to its selected backend. Host tokenization, data transfer, sampling control and output handling still contribute to the elapsed times. Disabling FP16 for this test leaves the Q8 model weights unchanged.
- Thermal status stayed at 0 in completed sensor samples. The battery temperature rose from 26.4 °C before the initial default test to 28.6 °C before the last workaround. These runs used USB charging and differing deadlines, so the charge-counter snapshots do not establish per-engine energy use.

The useful next isolation step is a numerically checked component comparison for text, flow and DAC on this device. A valid GPU integration would need to recover the same navigation text, complete repeated requests and outperform CPU on the Galaxy. The faster warm desktop Vulkan result does not establish those properties on Adreno.

## Reproduce the standalone benchmark

The [Windows cross-build script](../../experiments/irodori/build-vulkan-android.ps1) uses NDK r28b, a Visual Studio x64 developer PowerShell and Ninja. It uses the same speech.cpp and ggml revisions as v0.5 with Vulkan enabled. Apply the [offline CLI patch](../../experiments/irodori/android-local-cli.patch) and [synthesis timing patch](../../experiments/irodori/synthesis-timing.patch) to the speech.cpp checkout. Apply the [pipeline timing patch](../../experiments/irodori/vulkan-pipeline-timing.patch) within its ggml checkout. Both timing patches are optional at runtime. The feature probes in the NDK r28b shader compiler did not support cooperative matrix, integer-dot, BF16 or the two probed FP4/FP8 shader extensions. [Vulkan-Headers 1.4.350.0](https://github.com/KhronosGroup/Vulkan-Headers/tree/vulkan-sdk-1.4.350.0) · [SPIRV-Headers 1.4.350.0](https://github.com/KhronosGroup/SPIRV-Headers/tree/vulkan-sdk-1.4.350.0)

```powershell
.\experiments\irodori\build-vulkan-android.ps1 -Source $speechSource -Build $buildDir `
    -Ndk $ndk -VulkanHeaders $vulkanHeaders -SpirvHeaders $spirvHeaders
```

Stage the resulting `speech` executable as `speech-vulkan` in an isolated `/data/local/tmp` directory with the [benchmark wrapper](../../experiments/irodori/benchmark-android.sh), the local model, the cached condition and a UTF-8 prompt file. Use `chmod 700 speech-vulkan`, then run these commands from that directory. The bounded command may leave an open-ended WAV if interrupted before the header is finalized.

```sh
SPEECH_NO_UPDATE_CHECK=1 ./speech-vulkan devices
IRODORI_SPEECH_EXECUTABLE=./speech-vulkan SPEECH_IRODORI_TIMING=1 SPEECH_VK_PIPELINE_TIMING=1 \
    timeout -k 2 24 sh benchmark-android.sh model.gguf reference_02.voice.gguf nav-repeat.txt navigation.wav 6 Vulkan0
```
