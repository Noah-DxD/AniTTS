# Pocket Japanese mixed precision

The six-layer Pocket Japanese checkpoint has two weight files. The backbone runs text and voice-prefix prefill. The codec contains Mimi reference encoding, FlowLM generation and Mimi waveform decoding. The same pinned [BricksDisplay GGUF revision](https://huggingface.co/BricksDisplay/Pocket-TTS-ja-GGUF/tree/91b310ef9615d6ae585b38ef67a9e9e9a0f0a42d) supplies the Q8 and BF16 weights. Each mixed test creates its own conditioning cache.

The previous [BF16-flow experiment](POCKET-QUALITY-OPTIMIZATION.md) changed only 29 FlowLM tensors while retaining both mobile Mimi paths. Its Galaxy quality results varied by prompt. This experiment first swapped the two complete files, then selectively kept the Q8 waveform decoder to target the measured decoding cost.

## Desktop quality screening

The same four authorized references, full and short lengths, Japanese navigation and expressive targets, temperature 0.30, and seeds 42 and 73 produced 16 paired clips per configuration. Each comparison uses SenseVoice with punctuation, spacing and the written form of 320 normalized and compares WeSpeaker embeddings with the full source recording. The Q8 and BF16 controls come from the earlier [v0.4 comparison](archive/V0.4-VOICE-QUALITY.md) with the same model pins and test inputs. Desktop RTF from separate runs serves as a timing reference.

| Backbone / codec | Weight bytes | Mean speaker cosine | Matching navigation ASR | Median desktop RTF |
| --- | ---: | ---: | ---: | ---: |
| Q8 / Q8 | 125,761,568 | 0.7167 | 12 / 12 | 0.390 |
| BF16 / BF16 | 236,202,016 | 0.7603 | 12 / 12 | 0.408 |
| Q8 / BF16 | 161,582,208 | 0.7471 | 12 / 12 | 0.270 |
| BF16 / Q8 | 200,381,376 | 0.7145 | 11 / 12 | 0.381 |
| Q8 / BF16 Mimi encoder only | 134,893,088 | 0.7198 | 11 / 12 | 0.254 |
| Q8 / BF16 Mimi encoder and FlowLM, Q8 Mimi decoder | 144,079,328 | 0.7176 | 12 / 12 | 0.261 |

Q8 backbone plus the full BF16 codec raised the two-seed mean in all eight reference conditions compared with Q8, with 12 of 16 individual samples scoring higher. It led the full BF16 model on the full expressive reference, 0.8202 versus 0.7820. The reciprocal swap produced a slightly lower mean than Q8 and missed one navigation readback.

The encoder-only test upgraded 23 tensors. Keeping the BF16 encoder and FlowLM together upgraded 52 tensors. In the full BF16 codec swap, changing only the Mimi decoder back to Q8 preserved all 16 output lengths and dropped mean speaker cosine from 0.7471 to 0.7176. This points to the waveform decoder as an important contributor to the tested similarity gain. The two selective variants stayed at the desktop screening stage.

## Galaxy S25 Ultra CPU measurements

An isolated native ARM64 probe used six CPU threads, temperature 0.30, seed 42, identical references and prompts, and separate fresh cache directories. The full navigation reference is 18.60 seconds. Cold end-to-end first PCM sums model load, new reference enrollment and synthesis to first PCM. Warm measurements use the immediately repeated prompt with the reference already prepared. RSS is the stand-alone process high-water mark and includes runtime allocations.

| Full-reference navigation, two-callback single-prefix probe | Q8 / Q8 | Q8 / BF16 |
| --- | ---: | ---: |
| Model load | 215 ms | 407 ms |
| New reference enrollment | 3,294 ms | 5,364 ms |
| Cold end-to-end first PCM | 3,762 ms | 6,057 ms |
| Warm first PCM | 191 ms | 242 ms |
| Warm synthesis total | 1,385 ms | 2,173 ms |
| Output | 4.64 s | 4.64 s |
| Warm RTF | 0.30 | 0.47 |
| Warm prompt prefill | 101 ms | 94 ms |
| Warm Mimi decode work | 530 ms | 1,310 ms |
| Peak RSS for navigation | 1.15 GiB | 1.12 GiB |

The single-prefix run emitted the first 320 ms and the remainder in two callbacks. Its estimated warm navigation gap was 874 ms for Q8 and 1,611 ms for the BF16 codec swap. The totals include both decoder passes. A buffered request uses one complete decode before delivering audio, so its first-PCM time comes from a separate run.

The multi-prefix run covered six requests, including the cold and repeated navigation request, both turns, the long navigation target and the expressive target. Both variants used the app's four-frame starting cadence. Q8 kept the audio queue supplied across all six requests. The BF16 codec made the repeated prefix passes too expensive for continuous playback.

| Warm full-reference navigation, multi-prefix | Q8 / Q8, four frames | Q8 / BF16, four frames | Q8 / BF16, eight frames |
| --- | ---: | ---: | ---: |
| First PCM | 180 ms | 432 ms | 421 ms |
| Synthesis total | 2,193 ms | 6,464 ms | 7,230 ms |
| RTF | 0.473 | 1.393 | 1.558 |
| Mimi decode work | 1,417 ms | 5,108 ms | 6,286 ms |
| Estimated playback gap | 0 ms | 2,432 ms | 2,489 ms |
| Worst gap across the six requests | 0 ms | 5,408 ms | 5,742 ms |

Clip length for the longest navigation target was 7.04 seconds. The hybrid took 11.21 seconds with four-frame repeated prefixes and 12.64 seconds with an eight-frame start. These results favor buffering the hybrid before playback and retaining the existing progressive cadence for Q8.

Across nine distinct outputs, the BF16 codec swap improved mean speaker cosine from 0.7570 to 0.7809. Seven clips scored higher, including the long navigation target (0.8005 to 0.8482) and the short-reference expressive target (0.7663 to 0.8175). Both variants recovered the spoken distances and turn directions in the ASR checks. Both produced the same character substitution for a street name in the long prompt, which needs a listening check. Both retained the two expressive clauses, with differences in the opening interjection.

During the single-prefix tests, the battery sensor read 23.6 °C before the BF16 codec run, 24.8 °C between variants and 26.6 °C after Q8. The USB-connected charge counter decreased by 39.2 mAh over the session. In the later four-frame multi-prefix tests, the battery sensor rose from 29.1 to 31.2 °C and the counter decreased by 29.4 mAh. Android thermal status remained 0 at the sampled times. The elapsed times and temperature differed by run, so these readings describe the whole device.

## Reproduction

Use the pinned [Q8](../app/src/main/assets/model-pocket.json) and [BF16](../app/src/main/assets/model-pocket-bf16.json) assets already installed for AniTTS. Run [quality_matrix.py](../experiments/pocket/quality_matrix.py) with the selected backbone and codec, the same private case plan, local SenseVoice and WeSpeaker models, four threads, `--temperatures 0.30` and `--seeds 42 73`. For the two selective codecs, run [mix_codec_weights.py](../experiments/pocket/mix_codec_weights.py) with NumPy and `gguf-py` from the llama.cpp submodule of codec.cpp v0.1.0.

```sh
python experiments/pocket/mix_codec_weights.py --q8 codec-q8_0-lm-q8_0.gguf --bf16 codec-bf16.gguf --mode q8-mimi-decoder --output local-results/codec-q8-mimi-decoder.gguf
```

Use `--mode bf16-mimi-encoder` for the encoder-only variant. The builder keeps the layout required by each original convolution representation and verifies each output tensor's stored type, layout and bytes. Use a fresh cache and results directory for each configuration.

The [ARM64 native build](../experiments/pocket/build-native.ps1) includes the probe. From its staged directory on the device, with the original `inputs/cases.tsv` and matching WAVs available locally, use:

```sh
LD_LIBRARY_PATH=lib ./pocket-probe model/pocket-tts-ja-q8_0.gguf model/codec-bf16.gguf inputs results-hybrid 6 cpu 160 0.30 42 4 single no-reuse 0
```

Replace `single` with `multiple` for repeated-prefix playback measurements. Change `4 single` to `0 single` for a buffered run. The probe writes stage timings, maximum estimated playback gaps and PCM WAVs. Use [assess_audio.py](../tools/assess_audio.py) and the [offline listening page](../experiments/pocket/listening_set.py) for paired checks. Listening ratings for resemblance, naturalness, pronunciation and expression remain essential before choosing a variant.
