# S1-mini inference

The Android and desktop builds compile the same Kotlin tokenizer, prompt builder, sampler and ONNX execution loop. The model pack is pinned to `d4190d8a5741586f4e4253ff358e8d5e90c33bb5`. The compatible upstream implementation is Fish Speech commit `d3df50503b36314a964f66cac1af1e19e95bcfa3`, the parent of the first S2 beta commit. It includes the June 2025 S1 content-sequence and timbre fixes. [Conversion](https://huggingface.co/crobs808/voicex-s1mini-onnx/tree/d4190d8a5741586f4e4253ff358e8d5e90c33bb5/int8) · [Pinned S1-mini generation code](https://github.com/fishaudio/fish-speech/blob/d3df50503b36314a964f66cac1af1e19e95bcfa3/fish_speech/models/text2semantic/inference.py) · [Upstream S1 quality fix](https://github.com/fishaudio/fish-speech/commit/83afe683e4524079b781d6f1f561bd825b5407c1)

## Export contracts

The machine-readable inventory contains every input and output name, ONNX element type, dimension expression, external initializer location and operator count. Reproduce it with `python tools/inspect_graphs.py PATH_TO_INT8 docs/graph-contracts.json` using host Python and ONNX 1.20.1. The extractor reads graph metadata without allocating the external weights. [Graph inventory](graph-contracts.json)

| Graph | Data and position inputs | KV inputs | Main outputs |
| --- | --- | --- | --- |
| slow_prefill | `in_0` int64 [1,11,T], `in_1` int64 [T] | `in_2…57` float32 [1,8,0,128] | `linear_140` float32 [1,1,155776], `slice_58` float32 [1,1,1024] |
| slow_decode | `in_0` int64 [1,11,1], `in_1` int64 [1] | `in_2…57` float32 [1,8,P,128] | Same logits and hidden state |
| fast_prefill | `in_0` float32 [1,1,1024], `in_1` int64 [1] | `in_2…9` float32 [1,8,0,64] | `linear_20` float32 [1,1,4096] |
| fast_decode | `in_0` int64 [1], `in_1` int64 [1] | `in_2…9` float32 [1,8,P,64] | `linear_20` float32 [1,1,4096] |
| dac_encoder | `audio` float32 [1,1,S] | — | `indices` int64 [1,10,ceil(S/2048)], `indices_lens` int64 [1] |
| dac_decoder | `indices` int64 [1,10,T] | — | `tanh` float32 [1,1,2048 × T] |

T is the input sequence length for each graph, P is the existing KV length and S is the mono 44,100 Hz sample count. Slow attention uses 28 layers, fast attention uses four. Each layer returns two caches. For input index i + 2, its preceding output is `cat` when i = 0 or `cat_i` otherwise. Prefill returns a cache spanning the whole input. Decode appends one position. The 4,096-row slow rotary-position and causal-mask initializers bound the complete reference, target and generation sequence. All graph inputs and outputs use the batch size one.

Each graph resolves its own adjacent `.onnx.data` basename. Slow prefill and slow decode have byte-identical external files but request different names. The graphs use IR 10. DAC encoding uses opset 20 and the other graphs use opset 18. Both slow graphs **and fast decode** contain dynamic integer matmuls. The fast prefill and DAC graphs use floating-point execution. [ORT Mobile](https://onnxruntime.ai/docs/get-started/with-mobile.html)

## Tokenization and conditioning

1. Decode the selected reference to mono float samples and normalize its peak. The encoder handles padding to a multiple of 2,048 samples. Use the reported valid length and store codebooks in channel-major order. Book zero has 4,096 possible values. Each of the nine residual books has 1,024.
2. Load byte-to-rank merges from `tokenizer.tiktoken` and structural IDs from `special_tokens.json`. The pre-tokenizer is S1's modified Unicode punctuation and number pattern. Structural markers are added by the application. The user-entered text is encoded literally. In this pack `<|speaker:0|>` consists of seven ordinary BPE tokens. The tests compare the actual vocabulary against ID sequences obtained independently with upstream FishTokenizer and tiktoken.
3. Construct an 11-row prompt. Start with the interleave token. For each reference, append the speaker marker, its exact transcript, its codes and the end-of-message token. Append the speaker marker and the requested text. Text fills row zero, with zeroes in the other rows. Each reference frame fills row zero with 151658 + book zero and rows 1 through 10 with the ten unshifted codes. Multiple references remain distinct transcript/audio turns. [Upstream prompt packing](https://github.com/fishaudio/fish-speech/blob/d3df50503b36314a964f66cac1af1e19e95bcfa3/fish_speech/content_sequence.py) · [Upstream tokenizer](https://github.com/fishaudio/fish-speech/blob/d3df50503b36314a964f66cac1af1e19e95bcfa3/fish_speech/tokenizer.py)
4. Run slow prefill with contiguous positions beginning at zero. Sample from valid semantic IDs or end-of-message. End-of-message is 151647. For a semantic ID, subtract 151658 to obtain book zero. Fast prefill consumes the slow hidden state at position zero. Each of the nine fast decode calls consumes the previous code and its position from 1 to 9. Sample the first 1,024 logits for each residual.
5. Append the semantic ID and ten raw codes to the slow model. Pass the previous ORT cache tensors directly by name. The caller retains the old result until the new call returns, then closes it. Reset fast KV at each acoustic frame. Temperature and nucleus threshold are configurable. A 16-frame repetition window applies a 1.1 penalty. An end token, cancellation, graph error or exhausted context terminates generation. The app surfaces errors for empty speech and context exhaustion.
6. DAC accepts ten codebooks in channel-major order. Its exported decoder has causal temporal convolutions and attention, with no state input. Decode prefixes at 8, 28 and 68 frames, then every 40 frames and at end. Emit each new suffix once as mono signed PCM16. Re-decoding longer prefixes adds CPU cost. Long requests are split at existing punctuation or whitespace when possible. [S1 DAC configuration](https://github.com/fishaudio/fish-speech/blob/d3df50503b36314a964f66cac1af1e19e95bcfa3/fish_speech/configs/modded_dac_vq.yaml)

The optional stateful CPU decoder uses the same acoustic codes and callback boundaries. Its attention and vocoder graphs accept only new frames and the retained state. State resets at segment boundaries. The exported whole-prefix decoder remains the default. [Incremental graphs](FISH-DECODER-ASSETS.md) · [Galaxy comparison](archive/V0.7-FISH-ACCELERATION.md)

The optional shared-KV transformer uses the original `slow_prefill` graph and the same absolute positions and cache layout. The slow single-step graph accepts capacity-sized `[1,8,bucket,128]` K/V inputs with matching pinned outputs. The valid length is derived from the absolute position. Each append mutates only the new slot. Capacity grows in 64-position buckets with a valid-prefix copy. The mapped state is scoped to the current segment and never modifies a cached reference prefill. The fast transformer and acoustic code sampling are shared with the original path. [Parity checks and operator profile](archive/V0.8-TRANSFORMER-ACCELERATION.md)

## Reference KV reuse

The first synthesis for a voice uses regular parallel prefill. A subsequent short request can build or reuse the reference-only slow KV tensors. The key is an exact comparison of packed transcript and codebook columns, including the final speaker marker. When this key changes the previous cache is closed. Each target text token goes into row zero with its actual position after the prefix and zero-filled acoustic rows. Work on the target owns separate growing results. Only the reference-only prefill result is retained.

This cache holds at most 1,024 reference positions, about 224 MiB of KV storage. Incremental text processing is limited to eight target tokens, since its cost increases linearly with the number of serial slow calls. Longer targets retain parallel prefill. Dynamic activation quantization can produce different stochastic outputs for the same seed when target tokens are processed in different shapes.

The included desktop diagnostic opens all generation sessions, measures full prefill, builds the reference-only cache, measures the same text and seed with the cache, then measures a different instruction using the same cached voice. Each case saves PCM and timing data. On Windows, after `gradlew.bat :benchmark:installDist`, run the following from the project directory. This diagnostic requires a local FFmpeg executable.

```powershell
java -Xmx2g -cp 'benchmark/build/install/benchmark/lib/*' dev.animetts.benchmark.PrefixBenchmarkKt .work/model references bench-results/prefix ffmpeg
```

## Measured short-instruction behavior

All three cases below used reference_02, four desktop CPU threads, temperature 0.8, top-p 0.8 and seed 42. The first request used the standard eight-frame opening block. Requests using the reference cache emitted four frames in the first block and added 20 and then 40 frames per block. Reference-only preparation took 2,377 ms and preceded the cached request timers. Other development workloads shared the host during measurement.

| Prompt and path | First PCM | Total | Output | SenseVoice Japanese readback |
| --- | ---: | ---: | ---: | --- |
| 右折してください。 full prefill | 6,245 ms | 22,321 ms | 65,536 samples | 右へしてください。 |
| 右折してください。 cached reference | 2,827 ms | 20,080 ms | 65,536 samples | 右折してください。 |
| 左折してください。 same cached reference | 3,827 ms | 19,132 ms | 61,440 samples | 左折してください。 |

An earlier eight-frame comparison measured 3,631 ms and 2,914 ms to first PCM for full prefill and the cached version of the right-turn instruction. Run-to-run system load affects these single observations. The final repeat preserved the right and left directions in the independent recognizer's readback. Speaker-embedding cosine against reference_02 was about 0.74 for full prefill and 0.70 for the two short cached outputs. Human voice-similarity and in-car listening assessments remain open.

The desktop synthesis time exceeded the audio duration in every case. Playback can exhaust a block while waiting for the next one. The optional offline fallback and complete utterance cache matter for navigation under these conditions. Phone measurements are required before assigning a device latency.
