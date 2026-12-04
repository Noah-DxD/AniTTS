# Galaxy S25 Ultra QNN decoder probes

The standalone runner uses ONNX Runtime Android 1.29.0 with its QNN execution provider and Qualcomm AI Runtime 2.52.0. It loads a fixed-shape ONNX graph, runs three requests with identical inputs and saves the first output tensor and ONNX Runtime placement trace. The two test components stay outside the app.

| Galaxy component | CPU first / warm calls | Hexagon first / warm calls | CPU / HTP session open | HTP output agreement |
| --- | ---: | ---: | ---: | --- |
| Irodori fixed DACVAE decoder | 1,815 / 1,895 / 1,898 ms | 7,098 / 5,531 / 5,572 ms | 351 ms / 27.618 s | Max absolute error 0.01050, SNR 23.28 dB |
| Fish vocoder ConvTranspose stage | 30.84 / 27.26 / 23.04 ms | 24.44 / 14.11 / 15.14 ms | 7.23 ms / 429 ms | Max absolute error 0.00102, SNR 71.40 dB |

Both strict HTP sessions disabled CPU fallback. The ONNX Runtime traces show one `QNNExecutionProvider` partition executed in each request with no CPU kernel events. The QNN CSV records accelerator and RPC execution. The phone used the HTP V79 libraries. All three HTP outputs for each component were byte-identical across repeats. The Irodori decoder ran slower on HTP than the CPU and differed numerically on the deterministic synthetic latent. The Fish stage used a real intermediate tensor captured from generated Japanese speech. Its speedup is for one layer and excludes CPU–NPU transfers that would be needed around it in a full engine.

QNN GPU session creation failed for both graphs. In each, a layout-converted `ConvTranspose` was inserted in the provider-specific NHWC domain before the provider declined the node, leaving an invalid graph. Both strict and hybrid mode failed to initialize the Irodori decoder. The Fish stage demonstrated the same failure with hybrid mode. The device exposes Qualcomm OpenCL libraries. Upstream ggml documents Adreno support for selected kernels. OpenCL coverage for the Irodori graph requires a separate runtime build and placement test. [QNN options and operator support](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md) · [ggml OpenCL support](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/OPENCL.md)

## Reproduce the test

1. Download and unpack the [ONNX Runtime QNN Android AAR](https://central.sonatype.com/artifact/com.microsoft.onnxruntime/onnxruntime-android-qnn/1.29.0) (SHA-256 `cc4cfd72a47703aee65d8e6ce7448fa7488e3fff6556f9d6d354ec1687347cfd`) and the [Qualcomm runtime AAR](https://central.sonatype.com/artifact/com.qualcomm.qti/qnn-runtime/2.52.0) (SHA-256 `02fb79bc70368e86a27c4d26f54cb030f51575f18ee1cc9bd5f2fdf195b30f6c`). Review their included license terms. The probe uses local files.
2. Cross-build `decoder_probe.cpp` with the Android NDK r28b ARM64 compiler. Link against the ORT AAR's native library.

```sh
aarch64-linux-android29-clang++ -std=c++17 -O2 -Wall -Wextra -Werror \
  -static-libstdc++ -I "$ort/headers" decoder_probe.cpp \
  -L "$ort/jni/arm64-v8a" -lonnxruntime -o decoder_probe
```

3. Use the pinned [community Irodori pack](https://huggingface.co/Ryoppi/Irodori-TTS-v4.1-Small-MF-ONNX-int8/tree/0701bc6758cbb364a9577d5799a90a45baa8ffa2). The file `dacvae_decode_qnn_fp16_f64.onnx` has SHA-256 `502c85da4e6255b3d7047359c58872ec62b0ea859edbfce36b606e36aebcd8f3` and is 130,748,618 bytes. Its actual input is FLOAT `latent[1,64,32]`. The runner tests a deterministic latent if no input file is provided. For Fish, generate the optional real-input stage and use its fixture file in the same directory as the graph's weight sidecar. [Fish stage reproducibility](../../docs/FISH-STATEFUL-OPTIMIZATION.md)
4. Transfer the binary, graph and required native libraries to a private benchmark directory in `/data/local/tmp`. Include `libonnxruntime.so`, `libQnnHtp.so`, `libQnnHtpPrepare.so`, `libQnnHtpV79Stub.so`, `libQnnHtpV79Skel.so`, `libQnnGpu.so` and `libQnnSystem.so` under `lib/`. Give the executable permission and run within that directory.

```sh
export LD_LIBRARY_PATH="$PWD/lib"
export ADSP_LIBRARY_PATH="$PWD/lib"
./decoder_probe irodori.onnx cpu irodori-cpu hybrid
./decoder_probe irodori.onnx "$PWD/lib/libQnnHtp.so" irodori-htp strict
./decoder_probe irodori.onnx "$PWD/lib/libQnnGpu.so" irodori-gpu hybrid
./decoder_probe stage.onnx "$PWD/lib/libQnnHtp.so" fish-htp strict view_110.raw
```

The `.f32` outputs are binary little-endian float tensors. Confirm that placement traces contain the expected provider before comparing latency and output. GPU and NPU performance depends on this graph, backend, firmware and software version.

The v0.7 extension accepts a directory of named FP32 inputs and a repeat count. It measures connected Fish decoder regions using nonzero real state. [Connected region measurements](../../docs/FISH-HTP-REGIONS.md)
