# Fish stateful vocoder profiling

The v0.8 Fish app spent 7.308 s in the incremental vocoder on the matched Galaxy S25 Ultra navigation request. The desktop investigation replays the pinned vocoder with 96 real acoustic frames from an authorized Japanese utterance. The same attention-conditioned latents drive every arm. Four chunks contain 8, 20, 40 and 28 frames. Windows CPU runs ONNX Runtime 1.27.0 with four threads and disabled thread spinning and memory patterns. Every arm receives one warm-up and three timed passes, with alternating order.

| Desktop CPU vocoder | Median first block | Median total | Worst total | PCM16 difference |
| --- | ---: | ---: | ---: | ---: |
| Original graph, CPU arena disabled | 594.78 ms | 6,826.78 ms | 7,456.94 ms | Control |
| Snake square as multiply | 592.63 ms | 6,356.82 ms | 7,403.74 ms | 0 samples |
| Original graph, CPU arena enabled | 301.95 ms | 4,266.42 ms | 5,830.56 ms | 0 samples |

Each arm produced 196,608 equally aligned samples with identical FP32 output. The Snake screen replaced 29 exponent-two powers that consume sine outputs with elementwise squares. The one-variable graph change reduced median time by 6.9%, with similar slowest runs. Using the ORT CPU allocation arena on the unchanged vocoder reduced median time by 37.5% in this desktop run. The same-process desktop setup does not isolate native allocation or measure the arena's memory retention. The app default keeps the standard allocator.

### Operator trace

This separate trace covered the same four chunks with native operator profiling enabled. Only CPU execution was recorded. Duration per operator is the sum of its profiled kernel events. The graph wall number also includes runtime work between kernels.

| Original graph | Calls | Total |
| --- | ---: | ---: |
| Graph wall time | 4 | 7,582.24 ms |
| Convolution, including fused convolution | 112 | 2,835.01 ms |
| Transposed convolution | 24 | 1,371.47 ms |
| Sine | 116 | 1,058.05 ms |
| Add | 228 | 524.46 ms |
| Multiply | 256 | 504.18 ms |
| Power | 116 | 250.37 ms |
| Concatenate | 80 | 217.51 ms |
| Slice | 112 | 64.58 ms |

The arena changed elapsed time without changing the vocoder graph. The trace measures kernel and graph duration and yields no allocation-only breakdown. These observations concern the vocoder component. They leave the slow and fast transformers, reference conditioning and Android playback outside the measured interval. [v0.8 stage timings](V0.8-TRANSFORMER-ACCELERATION.md#warm-fish-stages)

### Galaxy S25 Ultra decoder replay

The Galaxy ran the same 96 frames in the same four chunks with eight CPU threads and both stateful DAC sessions loaded in each isolated process. Airplane mode was enabled and Wi-Fi was disabled. The order was standard, arena, arena, standard. Each process ran once cold and three times warm. Warm figures pool six passes per configuration and show median / worst. Cold ranges cover two processes. The trace runs are separate from these timings.

| Android decoder-only metric | Standard CPU allocator | Vocoder CPU arena |
| --- | ---: | ---: |
| Cold first PCM | 1.638–2.058 s | 1.432–2.023 s |
| Cold total | 8.315–8.755 s | 5.525–6.094 s |
| Warm first PCM | 0.588 / 0.886 s | 0.379 / 0.585 s |
| Warm whole DAC | 7.508 / 8.920 s | 5.968 / 6.461 s |
| Warm vocoder graph | 7.252 / 8.581 s | 5.701 / 6.164 s |
| Warm process CPU | 27.601 / 32.348 CPU-s | 25.911 / 28.333 CPU-s |
| Median pre-run warm PSS | 784 MiB | 1,345 MiB |
| Maximum sampled warm PSS | 1,196 MiB | 1,354 MiB |

Median warm decoder time fell by 20.5%. The arena retained roughly 562 MiB more between warm requests and used roughly 159 MiB more at the highest sampled point. All six process WAV exports, including the two profiled runs, matched byte for byte. Every replay retained exactly 196,608 aligned samples. The separate Galaxy traces assigned every event to `CPUExecutionProvider`.

| Galaxy operator trace | Standard CPU allocator | Vocoder CPU arena |
| --- | ---: | ---: |
| Graph wall time | 6,335.1 ms | 4,664.2 ms |
| Convolution, including fused convolution | 2,619.0 ms | 2,585.5 ms |
| Transposed convolution | 954.2 ms | 877.0 ms |
| Sine | 961.3 ms | 673.0 ms |
| Multiply | 318.5 ms | 151.1 ms |
| Add | 285.5 ms | 154.7 ms |
| Power | 174.0 ms | 74.0 ms |
| Concatenate | 132.0 ms | 49.2 ms |
| Slice | 94.7 ms | 18.3 ms |

Thermal status stayed at 0. Battery readings before and after the timing arms covered 32.4–33.3 °C with the standard allocator and 32.4–33.0 °C with the arena. The handset remained USB-connected, so these runs cannot isolate inference energy. The allocator changes transient CPU memory reuse. The graph, model weights, hardware provider and decoder state remain the same.

### Full Fish synthesis on the Galaxy

The app ran an ABBA comparison in airplane mode, with Wi-Fi off, the same authorized reference and Japanese named navigation request, seed 42, eight threads, shared KV and the stateful DAC. Each arm ran a cold request and two warm requests. Synthesized-utterance caches were bypassed. All 12 WAVs were byte-identical across the two allocator settings.

| Metric | Standard vocoder allocator | Vocoder CPU arena |
|---|---:|---:|
| Cold first PCM | 8.198–8.420 s | 7.420–7.946 s |
| Cold total | 18.891–20.599 s | 16.563–17.680 s |
| Warm first PCM, median / worst | 2.401 / 2.652 s | 2.343 / 2.705 s |
| Warm total, median / worst | 13.688 / 14.503 s | 11.945 / 12.218 s |
| Warm real-time factor, median / worst | 3.31 / 3.51 | 2.89 / 2.96 |
| Warm process CPU, median | 50.266 CPU-s | 47.159 CPU-s |
| Peak warm PSS | 2.73 GiB | 2.98 GiB |
| Callback deficit, warm median / worst | 8.102 / 9.009 s | 6.323 / 6.524 s |

Median warm processing dropped 12.7% and peak PSS increased by approximately 256 MiB. The matched output duration was 4.133 s. Android thermal status stayed at 0 and battery readings across the arms were 33.0–34.2 °C. The app includes the CPU arena as an opt-in option for the stateful DAC. The provider display identifies it as CPU allocation. Its separate cache identity preserves previously prepared clips under their original allocator setting.

### Reproduce

Generate or reuse the same pinned stateful decoder graphs with the [existing DAC validation tools](../FISH-STATEFUL-OPTIMIZATION.md#stateful-vocoder-on-desktop). Use authorized local acoustic codes. Keep the output directory, traces and WAVs private.

```powershell
python tools/profile_fish_vocoder.py .work/private/decoder .work/private/speech.npy `
  .work/private/vocoder-profile --threads 4 --passes 3 --arena
```

For Android, install the debug app and test APK, and stage the same big-endian code fixture as `benchmark-input/real-96.codes` in the app's private files. The probe opens only the stateful DAC sessions. Run it in a fresh instrumentation process for each arm and alternate arm order. Each process runs one cold and three warm passes. The probe saves a JSON report and the decoded WAV. Check PCM equality across the two arms and compare peak and settled PSS before considering the arena for normal speech.

```powershell
adb shell am instrument --user 0 -w -r -e mode fish-vocoder-probe -e fixture real-96 `
  -e chunks 8,20,40,28 -e arena false -e threads 8 `
  dev.animetts.test/dev.animetts.test.MatrixInstrumentation
adb shell am instrument --user 0 -w -r -e mode fish-vocoder-probe -e fixture real-96 `
  -e chunks 8,20,40,28 -e arena true -e threads 8 `
  dev.animetts.test/dev.animetts.test.MatrixInstrumentation
```

Add `-e profileOps true` in separate runs for operator placement and duration. The first PCM measure stops at the instrumentation callback. Speaker playback and end-to-end speech generation require separate tests.

The app's existing `benchmark-backends` mode can compare the full Fish pipeline using identical prompts and reference conditioning. Use `-e backends FISH -e fishDecoder stateful -e fishTransformer shared -e warmRepetitions 3 -e fishArena false` for the control and repeat with `-e fishArena true`. The app uses a separate synthesis cache identity whenever the arena is active. The original DAC ignores this setting.
