# Fish and Qwen decoder investigation

## Fish Audio DAC cost

The Galaxy S25 Ultra's earlier eight-thread graph profile for a 92-frame navigation utterance spent 11.052 s in four DAC decoder runs, compared with 8.848 s across the slow prefill, slow decode, fast prefill and fast decode runs. Those are cumulative graph execution times. The same request took 5.840 s to first PCM and 25.260 s to finish, including session initialization needed during synthesis. The separate 5.743 s reference preparation is outside those synthesis times. [Device benchmark method](BENCHMARKS.md)

`FishEngine` runs the DAC at the first emission threshold, after 20 more frames, then every 40 frames and once at end of speech when necessary. The export takes only `[1, 10, T]` codebook indices. Each call decodes all `T` frames and emits just the suffix after the previous callback. The original 92-frame cold path decodes prefixes of 8, 28, 68 and 92 frames, totaling 196 frame inputs to the decoder. [Synthesis code](../app/src/main/java/dev/animetts/engine/FishEngine.kt) · [ONNX graph inputs](graph-contracts.json)

The decoder protobuf's mask combines a causal triangle and a lower bound of `max(query_index - 128 + 1, 0)` and feeds eight attention softmax nodes. Each layer can depend on up to 128 positions. The graph also has six transposed convolutions. A 92-frame request fits inside the attention window, so dropping the early codebook frames is not equivalent to retaining each layer's state. Genuine incremental decoding needs a new export with attention and convolution state. [ONNX operator inventory](graph-contracts.json)

### Decoder-only allocation test

An exploratory desktop test used ORT 1.27.0 CPU with four threads, no thread spinning, all graph optimizations and memory-pattern allocation disabled. It fed fixed synthetic indices from Java `Random(20261129)` in `[0, 1023]` to the current decoder in four growing prefixes of 4, 24, 64 and 92 frames. Each value below sums only the four `session.run` calls. In each process the two variants ran in the indicated order, with a fresh session per variant. Timing does not include model loading and no handset PSS result is available for this change.

| Variant order | Arena disabled, two passes | Arena enabled, two passes |
| --- | ---: | ---: |
| Disabled, then enabled | 8.53 s / 8.78 s | 7.58 s / 7.97 s |
| Enabled, then disabled | 9.13 s / 8.03 s | 9.63 s / 8.90 s |

Arena selection did not change any of the 188,416 full-output PCM16 samples. The faster setting changed with the run order, so the test does not support enabling the arena. The synthetic 4-, 24- and 64-frame prefix results also matched the respective full-output prefixes closely, with a maximum absolute float error of 0.00000244 and at most one PCM16 unit of error per changed sample. This is a decoder numerical check, independent of the voice and pronunciation of a real generation. The default allocator and emission policy remain in use.

A bounded next experiment is to keep the first emission threshold and remove one later decoding checkpoint for the same saved codebook sequence. This reduces decoder invocations. It also lengthens the interval between PCM callbacks. Replay the measured callback timings against the delivered audio duration, record actual playback gaps, and compare first PCM, total, PSS and waveform error against the existing cadence. A total-time improvement alone does not justify a change that makes instructions harder to hear or delays the first sound. Keep a true stateful export separate from this cadence test.

## Qwen3-TTS GGUF streaming

Qwen already emits frame-level partial audio. The pinned `alm_streamer` waits for eight decodable frames for its first pass, then re-decodes `[0, available)` whenever enough new frames are ready. It withholds 320 ms at the right edge, crossfades a 20 ms join and decodes the remaining tail at end of speech. The model metadata specifies 24 kHz audio, a 1,920-sample hop and a 72-frame decoder attention window across eight transformer layers. Changing the `stream_chunk_ms` argument affects later polls, while the initial threshold stays at eight frames. Repeated prompts can reuse graphs of the same shape, but their PCM computation still runs on the prefix at each checkpoint. [Streamer](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/common/audio_lm_c.cpp#L22-L112) · [Shape-keyed Qwen decoder](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/src/models/qwen3_tts_tokenizer.cpp#L634-L685)

An earlier standalone Galaxy CPU test used the same navigation target, 6.6-second reference excerpt and seed 42. With 200 ms chunks the prepped request returned first PCM in 1.475 s and completed in 43.949 s with 18 callbacks. With 600 ms chunks it returned first PCM in 1.400 s and finished in 21.968 s with eight callbacks. Both WAVs were 4.64 s. The 200 ms run freshly encoded conditioning, while the 600 ms run loaded it. The observed time reduction is consistent with fewer full-prefix decode calls. These runs did not randomize arm order or control cache state, and the 600 ms run still generated slower than playback. The app already uses 600 ms. [Stable app measurements](BENCHMARKS.md)

The next bounded test can use the existing standalone probe with chunks of 600 and 960 ms in alternating order and the same loaded Qwen speaker file, fixed seeds and prepared prompts. For a 58-frame utterance the pinned polling schedule decodes 282 frame inputs at 600 ms versus 218 at 960 ms. Those are calculated input counts, not speed measurements. Keep the first eight-frame probe unchanged. Record `tts_runner_result.decode_ms`, callback timestamps and cumulative PCM samples as well as elapsed time and PSS. Compare WAV duration, automatic Japanese readback and perceived joins. Count how often playback would have exhausted the audio already delivered before the next callback. A new cadence should improve total time without a worse gap profile. Keep true decoder state reuse separate from this change.

Fish and Qwen stay selectable. This investigation added no change to their production audio paths. Private references, generated audio and raw result files remain outside version control.
