# Fish connected decoder regions on Hexagon

The Galaxy S25 Ultra ran three connected Fish S1-mini vocoder regions on Hexagon V79. All timed HTP requests used strict QNN placement with CPU fallback disabled. The connected graphs were slower than ORT CPU. The final waveform region also showed large output divergence. They remain standalone component experiments.

## Graphs and fixtures

The extractor starts from the pinned eight-frame stateful vocoder. It takes the third decoder stage's `view_110` activation, shape `[1, 384, 2048]`, as the common entry point. Desktop ORT feeds the first two eight-frame chunks of previously captured Japanese navigation acoustic codes through the original attention head and the fixed stateful vocoder. The second fixture includes the real overlap and convolution histories from the first chunk. The three extractions matched the desktop source outputs exactly on both fixtures.

| Region | Connected computation | Primary output | Carried tensors | Nonzero state values in the timed fixture | Model file |
| --- | --- | --- | ---: | ---: | ---: |
| Overlap | 4× transposed convolution, overlap addition, causal crop and bias | `slice_24`, 1 × 192 × 8192 | 1 | 768 | 2,375,994 bytes |
| Residual | Overlap region and the first pair of Snake activations and residual convolutions | `add_3242`, 1 × 192 × 8192 | 2 | 1,920 | 3,632,509 bytes |
| Waveform | Two full decoder stages from the same boundary, including the final projection and Tanh | `tanh`, 1 × 1 × 16384 | 9 | 24,000 | 7,594,222 bytes |

Model files and raw activations are local experiment artifacts. Each repeated device request uses the same captured second-frame-block tensors, including nonzero histories supplied as model inputs. The graphs return their new histories as outputs. The run exercises graph state I/O with real data and measures a fixed-bucket component. It does not time the complete Fish decoder or chain the HTP history output into a different request.

## Galaxy results

The standalone ARM64 probe used ONNX Runtime Android QNN 1.29.0, QAIRT 2.52.0 and four CPU threads. Each session executed one cold and four warm calls. The residual region ran HTP before CPU. The other regions ran CPU before HTP. Times cover the host ORT `Run` call, with host buffers and no file writes inside the timed interval. Peak RSS is for the Linux process. Battery temperature was 20.1 °C and Android thermal status 0 before and after the batch.

| Region | Provider | Session open (ms) | First call (ms) | Warm median / worst (ms) | Peak RSS (MiB) |
| --- | --- | ---: | ---: | ---: | ---: |
| Overlap | CPU | 34.83 | 31.22 | 21.27 / 21.84 | 61.6 |
| Overlap | HTP | 732.44 | 38.12 | 26.12 / 26.29 | 137.1 |
| Residual | CPU | 19.30 | 56.79 | 51.03 / 56.31 | 94.7 |
| Residual | HTP | 789.08 | 221.55 | 151.42 / 151.61 | 195.2 |
| Waveform | CPU | 45.66 | 192.98 | 177.17 / 185.66 | 151.8 |
| Waveform | HTP | 3,945.13 | 1,241.67 | 835.52 / 836.75 | 515.2 |

Each of the 15 strict HTP calls showed a QNN-only kernel event in ORT and accelerator execution in the QAIRT CSV. All five outputs per scope and provider were byte-identical across repeats. The profiler distinguishes QNN graph finalization, RPC time and hardware time. I/O byte counts are the logical sizes of the submitted FP32 tensors. Hardware time is a portion of RPC time. The difference between host ORT time and accelerator time includes transfers, conversion, waits and runtime work. The probe does not isolate a DMA transfer measurement.

| HTP region | Finalization (ms) | Warm median RPC / accelerator time (ms) | Input / output bytes | Peak output error | Output SNR vs CPU |
| --- | ---: | ---: | ---: | ---: | ---: |
| Overlap | 375.89 | 24.92 / 20.22 | 3,148,800 / 6,294,528 | 0.001226 | 69.29 dB |
| Residual | 586.12 | 149.89 / 120.12 | 3,153,408 / 6,299,136 | 3.5305 | 26.18 dB |
| Waveform | 3,670.22 | 833.60 / 658.61 | 3,241,728 / 161,536 | 1.0163 | 5.62 dB |

Even the waveform region's accelerator time alone exceeded the whole CPU call by 3.7×. The last warm HTP per-node trace assigned 211.1 million of 426.5 million cycles to the Snake `Sin` and square `Pow` nodes, versus 32.0 million to convolution nodes. The waveform differed by up to 33,301 PCM16 counts across 16,384 samples. The overlap state remained near 70 dB SNR, while later causal histories fell to around 1 dB or lower. These results rule out the tested connected FP32 model partitions as production paths. QAIRT applies floating point accelerator precision rules internally. The output comparison does not pinpoint the first divergent operator or establish that FP16 precision alone caused the drift. [QNN placement and FP16 behavior](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md)

The earlier isolated transposed convolution was faster on this device. The added crop, overlap, state traffic and downstream layers change the work and numerical behavior. The CPU decoder continues to use its original weights and precision. [Isolated v0.6 test](../experiments/qnn/README.md)

## Reproduce locally

Generate a fixed first-block graph from the locally installed INT8 model and extract the three regions with an authorized private acoustic-code fixture. Use a fresh private output directory.

```powershell
python tools/fish_dac_vocoder.py .work/model .work/fish-fixed-8 --fixed-frames 8
python experiments/qnn/fish_regions.py .work/fish-fixed-8 .work/private/generated.npy .work/fish-htp-regions
```

Build and stage the ARM64 probe and runtime libraries as in the [QNN probe instructions](../experiments/qnn/README.md). Place the generated graph and its corresponding fixture directory on the device. Only the input `.raw` files are required there. Keep the `expected-*.raw` files for the comparison on the host. A fixture directory activates the probe's named-tensor mode. Use the same nonzero-history fixture for each provider, save the CSV and JSON profiles and compare the last warm output and state files.

```sh
export LD_LIBRARY_PATH="$PWD/lib"
export ADSP_LIBRARY_PATH="$PWD/lib"
mkdir -p out
./decoder_probe waveform.onnx cpu out/waveform-cpu hybrid waveform-1 5
./decoder_probe waveform.onnx "$PWD/lib/libQnnHtp.so" out/waveform-htp strict waveform-1 5
```

## Fast decoder QKV projection

The local projection probe extracts the first QKV linear layer in `fast_decode.onnx`, from `mul_2[1,1,1024]` to `linear[1,1,2048]`. It captures the actual embedding and RMS normalization output from codes used by the fast loop. The original graph preserves its `DynamicQuantizeLinear`, rank-two INT8 weights, `MatMulInteger`, cast and rescaling. The alternative uses static U8/U8 QDQ calibration while preserving the original dequantized weight values. It maps INT8 values and their zero point into the unsigned range together. This keeps the two experiments small enough to isolate placement and call overhead from the transformer and KV caches.

| Projection and provider | Session open (ms) | First call (ms) | Warm median / worst (ms) | Peak RSS (MiB) |
| --- | ---: | ---: | ---: | ---: |
| Original dynamic, CPU | 10.36 | 1.278 | 0.031 / 0.035 | 24.8 |
| Original dynamic, strict HTP | Rejected CPU assignment | — | — | — |
| Static QDQ, CPU | 12.10 | 0.430 | 0.078 / 0.088 | 26.1 |
| Static QDQ, strict HTP | 255.41 | 3.317 | 1.630 / 1.891 | 107.2 |

The static QDQ graph placed on HTP for all five runs. The warm median accelerator execution was 0.163 ms and RPC time was 1.019 ms for 12 KiB of logical I/O. QNN took 35.55 ms to finalize it. The original dynamic graph required CPU-assigned nodes on the tested runtime. QNN documents support for certain dynamic quantization fusion patterns. This exact graph and runtime result is narrower than that documented operator support. [QNN graph fusions](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md#op-fusions)

Static QDQ calibration used 365 unique embeddings from the first half of a private Fish utterance. Evaluation used 356 unique embeddings from its later frames. CPU QDQ output had 32.05 dB SNR and peak difference 0.3325 versus original CPU across those activations. On the timed activation, the HTP QDQ output had 33.52 dB SNR and peak difference 0.06728 versus original CPU. These are projection comparisons. They do not measure changes in generated codebooks or perceived speech. The dynamic CPU path remains the faster measured choice.

```powershell
python experiments/qnn/fish_projection.py .work/model .work/private/generated.npy .work/fish-projection
```

On the Galaxy, stage `dynamic.onnx`, `static-qdq.onnx` and the generated `input` directory. Run each graph using the same `decoder_probe` command shape as above, with `input` as the fixture argument and distinct output stems. Keep both generated model files and all activation fixtures private.
