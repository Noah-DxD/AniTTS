# Qwen3-TTS decoder experiments

## Runtime and waveform decoder

The probe uses Qwen3-TTS 0.6B Base Q4_0 and the pinned Qwen tokenizer GGUF. It builds against the exact codec.cpp release and the pinned llama.cpp and ggml submodules used by the app. It measures load, conditioning, prompt construction, prefill, backbone steps, acoustic heads, decoder calls, callback time and process RSS. The profiling moves no work to a GPU or NPU. [Pinned runner](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/common/tts_runner.cpp) · [Tokenizer implementation](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/src/models/qwen3_tts_tokenizer.cpp)

The stock stream decodes the available prefix, withholds 320 ms and crossfades a 20 ms join. Qwen's decoder has eight attention layers with a 72-frame causal window per layer. An output can depend on as many as 568 previous attention frames, plus causal convolution history. A raw one-window truncation would discard valid earlier information. Genuine state reuse requires per-layer attention, convolution and overlap state. The probe leaves this larger rewrite separate and tests two bounded scheduling changes. [Streaming implementation](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/common/audio_lm_c.cpp#L22-L113)

Google's LiteRT-LM package documents CPU, GPU and streaming paths for the 0.6B Base family and lists Japanese support. Its packaged workflow uses an enrolled speaker x-vector. The documented custom route requires separate off-device embedding extraction, and the runner example has no reference-transcript conditioning. That prevents a matched replacement test for the app's local WAV and transcript workflow. The measured native time in this cycle also favors addressing the waveform decoder before comparing alternative backbone quantizations. [LiteRT-LM model and limitations](https://github.com/google-ai-edge/LiteRT-LM/blob/main/omni/docs/Qwen3-TTS-12Hz-0.6B-Base.README.md#limitations)

- **Causal frame schedule.** An early four-frame decode, 16-frame continuation intervals and no speculative right edge reduce prefix work. Shorter prefixes can produce small waveform differences even when acoustic codes match.
- **Final tail reuse.** The original eight-frame probe, continuation cadence, reference handling, 320 ms right edge and 20 ms crossfade stay in place. If the final acoustic codes match the entire previous decode input, the probe emits the existing float tail with the original join calculation. If the final code sequence grew or changed, the probe runs the same final full-prefix decode as the baseline. This change only avoids an identical end-of-speech decode.

## Desktop feasibility

The probe reused existing local voice conditioning with six CPU threads and seed 42. On the baseline navigation clip, decoder calls accounted for 24.775 of 36.127 s, compared with 4.929 s in the autoregressive backbone and 4.913 s in the acoustic heads. The long baseline clip spent 103.630 of 130.726 s decoding a 9.760 s waveform. The host was shared with other development workloads during these single observations.

| Desktop case | Original decoder time | Causal schedule decoder time | Acoustic codes / samples | Peak PCM16 difference | SNR |
| --- | ---: | ---: | --- | ---: | ---: |
| Short turn | 5.484 s | 4.675 s | Exact / 49,920 | 34 | 51.46 dB |
| Navigation distance and turn | 24.775 s | 16.545 s | Exact / 117,120 | 20 | 67.22 dB |

The causal schedule reduced navigation decoding from eight calls to five. First PCM was 3.062 s in the baseline and 2.660 s with the candidate. Host load varied between arms. These desktop measurements describe decoder work and waveform differences. Exact-final mode with the stock schedule produced byte-identical short and navigation WAVs in the two desktop cases, both through the normal final decode.

## Galaxy S25 Ultra baseline and final-tail reuse

The standalone ARM64 CPU probe used six threads, seed 42, the 600 ms stock schedule and the same verified voice conditioning and navigation text as the Android app baseline. The four stock probe WAVs matched the five app control WAVs byte for byte. Timings and peak memory below belong to the standalone process. Its reported total and first PCM start after model loading. Cold synthesis reopens the model and reads the saved conditioning. Prompt preparation took 36 ms on the cold stock pass and cached conditioning took 0.53 ms. These timings cover an already enrolled voice.

| Navigation metric | Stock schedule | Final-tail reuse |
| --- | ---: | ---: |
| Cold model load | 1.212 s | 1.935 s |
| Cold first PCM after model load | 1.765 s | 2.404 s |
| Cold synthesis after model load | 24.632 s | 23.814 s |
| Warm first PCM, median / worst | 2.369 / 2.573 s | 2.556 / 2.557 s |
| Warm synthesis, median / worst | 26.256 / 26.437 s | 27.671 / 28.910 s |
| Warm real-time factor, median / worst | 5.86 / 5.90 | 6.18 / 6.45 |
| Warm prompt prefill, median | 0.764 s | 0.859 s |
| Warm autoregressive backbone, median | 1.416 s | 1.502 s |
| Warm acoustic code heads, median | 4.511 s | 4.765 s |
| Warm waveform decoder, median | 19.494 s | 20.502 s |
| Warm measured copying / callback delivery, median | 0.016 / 0.552 ms | 0.023 / 0.542 ms |
| Warm estimated callback lateness, median / worst | 20.345 / 20.367 s | 21.593 / 22.833 s |
| Decode windows per pass | 7 | 7 |
| Peak process RSS | 2.527 GiB | 2.526 GiB |

Both arms produced the same acoustic codes and exactly 107,520 PCM16 samples per pass. The stock waveform decoder consumed 74% of warm synthesis time. Final-tail reuse made zero cache hits. The runtime appends the EOS code row before reporting completion. The generation loop then exits before polling, so the final decode must consume one additional row even when the previous decoder call was close to EOS. This candidate stays in the lab. Battery temperature rose from 30.5 °C to 31.8 °C in the stock arm and to 33.6 °C in the candidate arm, while Android reported thermal status 0 throughout. The arms ran consecutively over USB. [Code observation](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/common/audio_lm.cpp#L816-L854) · [Generation loop and EOS flush](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/common/tts_runner.cpp#L490-L515)

## Galaxy causal scheduling comparison

The four-frame opening and 16-frame continuation schedule used the same saved conditioning, exact prompt, seed and six CPU threads as the stock comparison. The separately collected candidate arm ran on a cooler handset. The observed overall speedup includes that difference. Fewer waveform decoder calls, five instead of seven, directly reflect the new schedule.

| Navigation metric | Stock schedule | Causal schedule |
| --- | ---: | ---: |
| Cold model load | 1.212 s | 1.059 s |
| Cold first PCM after model load | 1.765 s | 1.163 s |
| Cold synthesis after model load | 24.632 s | 15.625 s |
| Warm first PCM, median / worst | 2.369 / 2.573 s | 1.285 / 1.329 s |
| Warm synthesis, median / worst | 26.256 / 26.437 s | 16.885 / 17.830 s |
| Warm real-time factor, median / worst | 5.86 / 5.90 | 3.77 / 3.98 |
| Warm prompt prefill, median | 0.764 s | 0.609 s |
| Warm autoregressive backbone, median | 1.416 s | 1.120 s |
| Warm acoustic code heads, median | 4.511 s | 3.546 s |
| Warm waveform decoder, median | 19.494 s | 11.552 s |
| Warm measured copying / callback delivery, median | 0.016 / 0.552 ms | 0.013 / 0.395 ms |
| Warm estimated callback lateness, median / worst | 20.345 / 20.367 s | 11.396 / 12.384 s |
| Decode windows per pass | 7 | 5 |
| Peak process RSS | 2.527 GiB | 2.532 GiB |

Warm median synthesis was 1.55× faster, and decoding time fell by 40.7%. Both schedules returned 4.480 s of audio. The causal schedule preserved every acoustic code, with 9,363 of 107,520 PCM16 samples changed, 211 counts peak difference and 48.91 dB waveform SNR across all four paired outputs. The two samples had the same SenseVoice readback, which differed from the requested wording. WeSpeaker cosine was 0.83038 stock and 0.83075 causal. Generated audio and the reference were retained together for local listening. The stock cadence remains the app default.

The candidate's battery temperature rose from 22.6 °C to 25.8 °C over USB with Android thermal status 0. Charge counter snapshots covered the full standalone experiment and charging. The PCM callback deficit still exceeds the audio duration, so beginning playback as soon as the first block arrives can leave extended gaps.

The Android JNI bridge shares the tested causal stream implementation with the stock-versus-candidate probe. The Qwen opt-in flag chooses the four-frame opening and 16-frame continuation intervals. Each segment owns its committed sample cursor and flushes through the existing end-of-speech callback path. Model selection, reference conditioning, codebook generation and the JNI callback size are shared with the stock Qwen mode.

## Reproduce the isolated probe

Build the ARM64 probe from the pinned codec.cpp source and libraries described in the [build guide](../BUILD.md). Use a separate output directory. `-ProbeOnly -QwenLab` enables the experiment and leaves the application bridge untouched.

```powershell
./experiments/pocket/build-native.ps1 -ProbeOnly -QwenLab -Output .work/qwen-lab
```

Use the [standalone probe format](../../experiments/pocket/README.md) to stage a private test plan with one Japanese target per row. Reuse the same saved conditioning file for matching arms. The examples below use the current 600 ms chunk setting, six CPU threads and seed 42. `ANIMETTS_QWEN_SAVE_CODES` saves the actual generated codebook frames only in the local results. Keep references, generated codes, WAVs and model weights outside Git.

```sh
export LD_LIBRARY_PATH=./lib
export ANIMETTS_QWEN_SAVE_CODES=1
./pocket-probe model/qwen3-tts-0.6b-q4_0.gguf model/codec-q8_0-lm-q4_k_m.gguf inputs baseline 6 cpu 600 - 42 0 multiple
ANIMETTS_QWEN_REUSE_FINAL=1 ./pocket-probe model/qwen3-tts-0.6b-q4_0.gguf model/codec-q8_0-lm-q4_k_m.gguf inputs final-reuse 6 cpu 600 - 42 0 multiple
ANIMETTS_QWEN_CAUSAL_FRAMES=16 ./pocket-probe model/qwen3-tts-0.6b-q4_0.gguf model/codec-q8_0-lm-q4_k_m.gguf inputs causal16 6 cpu 600 - 42 0 multiple
```

`qwen-stages.csv` reports decoder calls and cached final-tail hits. `timings.csv` measures first PCM and estimates callback lateness against immediate playback. Neither value measures when sound reaches an Android speaker. Compare the locally retained waveform and acoustic codes with `python experiments/pocket/compare_qwen_lab.py baseline final-reuse`.
