# CPU benchmarks and Android verification

These historical measurements are from one Galaxy S25 Ultra and a small set of Japanese prompts. The published tables contain aggregate results. The recordings, voice profiles, raw logs and WAVs stay with the original test workspace.

## Matched comparison on Galaxy S25 Ultra

All backends received `三百二十メートル先、次の信号を右折してください。`. Cold first PCM and total include model load and any required voice conditioning. Warm reuses the engine and prepared voice. The benchmark bypasses caching of finished audio and the backup engine, and samples process PSS every 250 ms. RTF is synthesis time divided by output duration and excludes preparation. A value below 1 means generation completed in less time than the output's duration. [Benchmark implementation](../app/src/main/java/dev/animetts/tts/BackendBenchmark.kt)

| Reference style | Backend | Pass | Preparation | First PCM | Total | Output | RTF | Peak PSS |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Expressive | Fish CPU, 8 threads | Cold | 7.598 s | 12.766 s | 48.667 s | 4.23 s | 9.72 | 3.00 GiB |
| Expressive | Fish CPU, 8 threads | Warm | 1.073 s | 3.516 s | 39.418 s | 4.23 s | 9.33 | 3.10 GiB |
| Expressive | Pocket CPU, 6 threads | Cold | 0.361 s | 5.348 s | 5.357 s | 5.04 s | 0.99 | 0.60 GiB |
| Expressive | Pocket CPU, 6 threads | Warm | 0.000 s | 2.621 s | 2.623 s | 5.04 s | 0.52 | 0.60 GiB |
| Expressive | Qwen CPU, 6 threads | Cold | 3.034 s | 7.048 s | 46.512 s | 4.96 s | 8.77 | 2.62 GiB |
| Expressive | Qwen CPU, 6 threads | Warm | 0.000 s | 3.028 s | 40.875 s | 4.96 s | 8.24 | 2.62 GiB |
| Navigation | Fish CPU, 8 threads | Cold | 6.877 s | 10.657 s | 47.284 s | 4.27 s | 9.46 | 2.95 GiB |
| Navigation | Fish CPU, 8 threads | Warm | 0.984 s | 3.192 s | 41.445 s | 4.27 s | 9.70 | 3.05 GiB |
| Navigation | Pocket CPU, 6 threads | Cold | 4.220 s | 6.391 s | 6.393 s | 5.04 s | 0.43 | 1.28 GiB |
| Navigation | Pocket CPU, 6 threads | Warm | 0.000 s | 2.088 s | 2.090 s | 5.04 s | 0.41 | 0.69 GiB |
| Navigation | Qwen CPU, 6 threads | Cold | 5.941 s | 8.669 s | 37.609 s | 4.48 s | 7.07 | 2.91 GiB |
| Navigation | Qwen CPU, 6 threads | Warm | 0.000 s | 4.309 s | 35.166 s | 4.48 s | 7.85 | 2.90 GiB |

Pocket led in first-PCM time on these passes. Its decoder delivered its first PCM almost at completion. Independent Japanese recognition recovered some instructions correctly and returned ambiguous turn or distance wording on others. Automated readback and speaker-embedding scores are diagnostics. Human intelligibility and perceived similarity still need evaluation. Callback timings exclude device audio output latency.

## External Android TTS client

The external probe completed offline Japanese synthesis on the Galaxy S25 Ultra. These runs used different text and preparation states. Early Pocket and Qwen checks predate the affinity-aware native worker cap.

| Backend and request style | First PCM | Completion | Output |
| --- | ---: | ---: | ---: |
| Fish, navigation | 8.913 s | 35.807 s | 4.41 s |
| Fish, expressive | 6.824 s | 43.786 s | 5.29 s |
| Pocket, right turn | 6.998 s | 7.004 s | 3.84 s |
| Qwen, left turn | 14.903 s | 66.929 s | 6.88 s |

In a separate Fish cancellation check, Android delivered `onStop` after 101 ms for a cancellation scheduled at 100 ms. Desktop Fish matrix first-PCM time ranged from 2.26 to 18.90 s across nine reference conditions. The desktop and separate-service runs use different timing boundaries from the matched comparison.

## Reproduce the tests

Run `:app:testDebugUnitTest` and `:benchmark:test`. Two tests need the pinned Fish tokenizer metadata. Fetch the two small files with `pwsh -File tools/fetch-int8.ps1 -TokenizerOnly` and set `FISH_MODEL_DIR` to that directory. The tests use JUnit assumptions when the files are absent. Use the full model pack for synthesis benchmarks.

On an ARM64 test device, import a model and a reference you have permission to use. In **Test → Benchmark installed engines**, choose **Run cold and warm passes**. An Android TTS request can interrupt the comparison. See the [build guide](BUILD.md) for building the instrumentation and external probe APKs. Device-side instrumentation requires a matching debug installation and local test fixtures. Keep your daily-driver TTS installation separate from this test setup.

For the desktop Fish matrix, run `./gradlew :benchmark:installDist` and provide an installed model directory, a local reference directory, and a new output directory. Use FFmpeg on your `PATH` or pass its full path. Each reference is a same-stem MP3 and TXT containing the exact transcript. Put a `matrix.json` beside them or pass it explicitly as the final argument.

```sh
benchmark/build/install/benchmark/bin/benchmark .work/model references bench-results/local-run 4 ffmpeg all
```

Create the following local matrix with your own reference. Set `clipEnd` to a phrase boundary in seconds, `prefixCharacters` to the length of the matching transcript prefix, and `sha256` to the lowercase SHA-256 of the MP3. Additional clip entries allow more conditions. The existing harness uses the expressive prompt for the `reference_03` case and navigation for the others.

```json
{
  "navigation": "少し先で道が二つに分かれます。",
  "expressive": "今日は空がとてもきれいですね。",
  "clips": [
    {"stem": "reference_02", "clipEnd": 3.0, "prefixCharacters": 12, "sha256": "REPLACE_WITH_YOUR_MP3_SHA256"}
  ]
}
```

The device matrix reads the same format through `python tools/device_benchmark.py --references references --plan references/matrix.json --out bench-results/device-run`. Install and activate a local Fish model before running. See `python tools/provision_test_device.py --help` for the optional provisioning harness. It requires a fresh test installation and local paired files or prepared profile ZIPs.
