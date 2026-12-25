# AniTTS navigation voice measurements

## What ran

Windows x64, Intel Core i5-11400H, 16 GB system RAM, GeForce RTX 3050 Ti Laptop GPU with 4 GiB VRAM, JDK 17, ONNX Runtime 1.27.0, Fish S1-mini INT8 revision `d4190d8a5741586f4e4253ff358e8d5e90c33bb5`. The loader verified all model assets against the app manifest. CUDA used runtime 12.9.79 and cuDNN 9.29.0.40, with only `dac_decoder` assigned to the GPU. See the [build and integration guide](voice-library.md).

All timing runs used the desktop JVM. No phone, ADB, Android Auto or live Phase 10 integration was involved. These are small-sample measurements on one laptop. The larger index benchmark uses synthetic PCM. No exported Kaoruko conditioning was available, so these runs cannot assess her voice likeness.

## Matched Japanese Fish run

One worker, four CPU threads, four wordings of 右折してください。 and two independent seeds per wording. The 5.45-second 48 kHz reference was synthesized locally with pyopenjtalk-plus 0.4.1.post11 and its default voice, with Sudachi reading correction disabled. Its transcript was 今日も一緒に出かけましょう。次の交差点をまっすぐ進んでください。 Temperature was 0.30 and top-p 0.80. All three methods generated 442,368 samples, or 10.031 s, across the same eight takes.

| Method | Decoder runs | Fish rendering | Generation with setup | Render time / audio time | Takes per minute including setup |
| --- | ---: | ---: | ---: | ---: | ---: |
| CPU | 12.260 s | 49.207 s | 68.987 s | 4.91 | 6.96 |
| CUDA, default algorithm search | 5.002 s | 44.178 s | 62.069 s | 4.40 | 7.73 |
| CUDA, heuristic search, shipped | 3.775 s | 42.276 s | 59.186 s | 4.21 | 8.11 |

Fish rendering includes the actual synthesis calls after engine preparation. The decoder column is the subset spent in ONNX decoder runs. Generation includes checksum verification, engine and voice preparation, rendering, signal validation and staging. The first CPU run also encoded the reference. The GPU runs reused its checked conditioning cache. The rendering column gives the closest comparison. Packaging, optional WAV export and recognition are separate.

Heuristic CUDA cut observed rendering time by 14.1% and accelerated the decoder by 3.25×. The autoregressive stages still ran on CPU. Generation is slower than real time and suitable for offline preparation. A separate profiled cue, 南へ進みます。, produced 1,006 CUDA and 151 CPU node events in the decoder session. ORT warned about CPU placement for some nodes and the ScatterND uniqueness condition. Matched CPU and heuristic CUDA clips had identical lengths per take and 60.71 dB aggregate waveform SNR after normalization. Waveforms differed by up to 63 PCM counts. This check covers the measured samples only.

## Readback and recovery

The bank contains complete recordings. All eight Japanese-reference clips passed signal checks. Offline SenseVoice Japanese INT8 readback matched six of eight on every provider configuration. Both takes of the original and the direct cue matched. One gentle take and one encouraging take were flagged. A separate four-recording pack containing the two matched wordings and both takes passed the strict review gate. It occupied 430,924 bytes. The sample is synthetic and for inspection only.

A second fixture used a Windows English synthetic reference at temperature 0.80. It exercised four instructions, each with four wordings and two takes. The turn-only batch rendered eight in 51.725 s. The next batch reused all eight and rendered 24 further takes covering a qualified distance, a numbered lane and a numbered roundabout exit in 378.287 s for 72.911 s of new audio. The resulting 32 recordings occupied 7,290,671 bytes including the index. All 32 passed signal checks, yet the strict Japanese readback checker flagged every one. Some differences involved directions and distances. A checked publication attempt failed and created no bank. Reference language and temperature both changed between fixtures, so this is not a controlled comparison of either factor.

The English-reference turn run resumed eight existing jobs in 0.036 s, with zero inference calls. The rebuilt library was byte-identical by SHA-256. A separate interrupted-worker test repaired only the failed task, the corrupted PCM and the missing receipt. A two-worker barrier test confirmed concurrent execution. Parallel Fish throughput was not measured on this single 4 GiB GPU.

Recognition used Sherpa ONNX 2.0.4 with the July 2024 SenseVoice Japanese-capable INT8 model at revision `2365baeacb507f821a0c8120fcee3d484dba7a07`. Recognition mismatches can indicate either mispronunciation or a recognition error. Review the original text, WAV, direction, numbers, units, timing and lane choices before accepting a production voice.

## Storage and lookup

Signed PCM16 mono at 44,100 Hz consumes 88,200 bytes per second. A 2.5-second average costs about 2.05 GiB per 10,000 recordings before the index. With four wordings and two takes, 10,000 different instructions would cost about 16.43 GiB before deduplication. Use the PC as the master store and pack only the needed route subset for Android.

The stress run used four workers, 10,000 distinct instructions, one 0.5-second deterministic signal per instruction, 50 warmup hits and 10,000 random hits. The full path includes exact matching, context selection, one file seek, PCM read, SHA-256 verification and history update. Results include OS file caching. The timing excludes TTS callback and speaker latency.

The final run wrote 441,000,000 PCM bytes into a 442,558,180-byte bank (422.06 MiB). The index and header added 0.353%. The index opened in 69.65 ms. Staging the synthetic signals took 11.17 s, revalidating all 10,000 on resume took 36.93 s, and packing took 8.48 s.

| Operation | Median | p95 | p99 |
| --- | ---: | ---: | ---: |
| Exact map hit | 0.6 µs | 1.2 µs | — |
| Full verified hit | 0.096 ms | 0.184 ms | 0.280 ms |

An earlier run during dependency downloads measured a median of 0.122 ms and p95 of 0.253 ms for the full path. Host load and file caching affect these timings.

For comparison the eight-take Japanese CUDA bank occupied 885,886 bytes. After 50 warmups its 1,000 verified lookups took 0.181 ms median and 0.323 ms p95. The much smaller bank reopened its index in 1.29 ms.

## Test coverage

- 105 Android host tests each passed for debug and release, including a 960-case matrix of distance, qualifier, direction, lane and exit combinations. The debug APK assembled.
- Nine desktop JVM tests passed, including tokenizer parity, batch recovery, duplicate and signal handling, v1 compatibility and checked publication.
- Two Python tests passed for the assessment layer, covering exact number and direction comparison, digest binding, deduplication and rejection.
- Route tests cover generation changes, deadline expiry, exact-text confirmation, stale and repeated cues, voice changes and anti-repetition without speculative consumption.

## PR 8 follow-up against the Phase 10 baseline

The lab baseline at `96560d8` provided the preload protocol, cache test and two synthetic regressions. Both tests failed unchanged on `1ead5e9`. After the fix, confirming a later miss retired earlier cues, and the spaced 50 m cue was urgent. The host suite covers failed speculation, unauthorized identities, route changes, expiry and 50 versus 51 m, including full-width numbers and kilometre equivalents.

### Storage and recovery

With `ANV2_LARGE_TEST=1`, a synthetic stream supplied 1,650 different full-length payloads. The importer wrote and validated **4,366,026,877 bytes** including the index, reopened the installed bank, and verified complete recordings at the beginning, past 2 GiB and past 4 GiB. Three runs of the import and readback section took 12.20, 9.08 and 7.97 seconds on the PC. These are warm host filesystem measurements. Fixture creation is outside the timer. Separate tests rejected short, oversized, corrupted and over-budget replacements without losing the prior bank.

### Fish pronunciation and offline publication

We used the synthetic Japanese reference, temperature 0.30, one worker, one original wording, one take and CUDA decoder acceleration described above. All 14 prompts used fictional or generic instructions. The first pass with compass and numeric readings matched 9 of 14 written sentences in strict Japanese recognition. Listening exposed unclear direction, turn and 800 m readings. Explicit turn and direction readings, katakana for the irregular 800 reading and a phonetic road prefix improved the second pass to 11 of 14. Unchanged renders were reused.

| Second pass | Strict matches |
| --- | ---: |
| Eight compass departures, including 北 as きた | 8 of 8 |
| North departure followed by an 800 m left turn | 1 of 1 |
| Spaced 50 m direction and second lane from the right | 2 of 2 |
| Road number, decimal kilometres and three-lane count | 0 of 3 |

The three flagged clips were excluded. The recognizer changed a road number, transcribed a decimal without the point and used a kanji digit for a lane count. This gate intentionally rejects uncertain matches. Listening to the synthetic sample does not establish Kaoruko pronunciation or validate a vehicle playback path.

The PC consumed an 11-row Phase 10 list with `--pack-only true`, an absent model directory and the checked work cache. It reused all 11 jobs without initializing Fish and wrote 2,123,663 bytes. Across 1,000 desktop lookups, the final run measured 0.263 ms median and 0.624 ms p95 for a verified hit. Deliberately passing all 14 checks, then attempting packing from an empty work cache, each failed and preserved the previous library and review list.

### Offline checks and remaining integration

- All 239 host JVM tests passed, including 105 app tests per build type, four probe tests per build type and 21 benchmark tests. All eight Python tests and the separate Java departure cache check passed.
- The ARM64 debug app, instrumentation and probe APKs assembled. The debug app passed signature and ZIP alignment verification. The offline SDK cache lacked the release lint dependency. The Pocket native bridge was unavailable in this offline Fish build.
- The engine implements [preload offers and playback acknowledgement](voice-library.md#phase-10-preloading). The private provider and player require separate wiring and device validation by the integration owner. No device performance or corrected full-sentence playback on Android Auto is claimed.
