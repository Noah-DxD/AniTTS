# Pocket TTS Japanese quality screening

The current mobile Q8 pack and a higher-precision flow codec were compared on a Windows CPU before changing the Android defaults. The short navigation reference improved acoustic similarity and reduced enrollment time. The results for expressive speech and the higher-precision codec varied by reference length and seed.

## Test method

The desktop CLI used codec.cpp v0.1.0 with four CPU threads. Both packs used the same Japanese Q8 backbone. The comparison used two existing local voices, one navigation sentence and one expressive sentence, with seeds 42 and 73. Each reference was decoded to mono 24 kHz while preserving its original amplitude. The short cuts ended at speech pauses. The speaker cache was prepared once per recording, length and codec. The CLI opened the model in a new process for each request and measured enrollment and offline synthesis stages.

Similarity is the cosine between a WeSpeaker ResNet34 LM embedding of the result and the embedding of its full reference recording. SenseVoice ran in Japanese mode. Both estimators ran locally. The numbers compare these particular samples. Voice resemblance and pronunciation still require listening.

## Reference length and temperature

The table reports the mean acoustic cosine over two seeds for the installed mobile Q8 pack. Enrollment milliseconds include the encoder and speaker save on the first run at the checkpoint's temperature of 0.30.

| Reference and prompt | Length | Enrollment | Flow temp. 0.15 | Flow temp. 0.30 | Flow temp. 0.45 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Navigation, full | 18.60 s | 2,561 ms | 0.7220 | 0.7064 | 0.7110 |
| Navigation, short | 6.60 s | 738 ms | 0.7269 | 0.7576 | 0.7741 |
| Expressive, full | 18.26 s | 2,540 ms | 0.7484 | 0.7950 | 0.7868 |
| Expressive, short | 8.35 s | 894 ms | 0.7006 | 0.7870 | 0.7528 |

All twelve Q8 navigation results retained 320 meters and the right turn in local ASR. At 0.30 the shorter navigation reference scored higher on both seeds. The shorter expressive reference scored higher on one seed and lower on the other. The expressive 0.15 short-reference pass at seed 42 produced 9.36 s of audio, scored 0.6143 and contained an ambiguous word in the recognizer output. Setting 0.45 helped navigation on average with the short reference and lowered both expressive means. The default remains 0.30.

The native continuous-latent path draws seeded Gaussian noise for the flow head. The GGUF metadata key `codec.lm.temperature` controls the variance, so it is the setting to sweep with `--override-kv codec.lm.temperature=float:0.30`. The CLI's ordinary `--temp` and `--top-p` sampling knobs address a token sampler. The metadata override applies when the codec loads. [Pinned flow implementation](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/common/audio_lm_family_flow.cpp#L131-L172)

## Quantization comparison

`codec-q8_0.gguf` stores 29 of the mobile codec's Q8 tensors as BF16, including the flow head's projections, speaker projection, feedback projection and end-of-speech projection. The other 142 tensor payloads match byte for byte. The speaker encoder hash matches. Both codec headers set flow temperature to 0.30 and preserve five frames after EOS.

| Reference and prompt | Mobile Q8 mean cosine | BF16 flow mean cosine |
| --- | ---: | ---: |
| Navigation, full | 0.7064 | 0.7163 |
| Navigation, short | 0.7576 | 0.7525 |
| Expressive, full | 0.7950 | 0.7485 |
| Expressive, short | 0.7870 | 0.8001 |

All four navigation outputs from the BF16 flow codec retained both route details in the readback. With this sample size there was no consistent desktop quality gain from increasing flow precision. A full BF16 pair is available for a future comparison. Only the 50 MB intermediate variant was fetched for this round. [Publisher's model card](https://huggingface.co/BricksDisplay/Pocket-TTS-ja-GGUF) · [Pinned file metadata](https://huggingface.co/api/models/BricksDisplay/Pocket-TTS-ja-GGUF/tree/91b310ef9615d6ae585b38ef67a9e9e9a0f0a42d)

| Higher-precision asset | Bytes | Published SHA-256 |
| --- | ---: | --- |
| `codec-q8_0.gguf` | 49,964,928 | `23b5046810b50c3afd19c3685ad68da80822a8e1b850ba9d159c1119420c7c74` |
| `codec-bf16.gguf` | 76,599,328 | `4179b2692cbd0a454229878d0b2faff922cb9f82150963585d555aa31853481f` |
| `pocket-tts-ja-bf16.gguf` | 159,602,688 | `de7005ed35943791245d73a8d4681b34b7371fa609174df4af11736c2efc3ba0` |

## Galaxy S25 Ultra quality checks

The standalone ARM64 probe used six CPU threads, seed 42 and the app's normal Japanese punctuation conversion. Each pair used the same sentence and reference source, with either the whole recording or a shorter cut. The local recognizer recovered the distance, signal and right turn for both navigation lengths and recovered the intended direction for both short turns. Both expressive outputs retained the two main clauses. The interjection varied or dropped.

| Mobile Q8 reference and prompt | Length | Enrollment | Synthesis | Output | Speaker cosine |
| --- | ---: | ---: | ---: | ---: | ---: |
| Navigation, full | 18.60 s | 2,787 ms | 1,662 ms | 4.64 s | 0.7306 |
| Navigation, short | 6.60 s | 727 ms | 1,534 ms | 4.72 s | 0.7531 |
| Expressive, full | 18.26 s | 2,637 ms | 1,819 ms | 5.12 s | 0.7671 |
| Expressive, short | 8.35 s | 838 ms | 2,095 ms | 6.16 s | 0.7663 |

Shortening this navigation reference reduced enrollment by 74% and raised its similarity score by 0.0225. The shorter expressive reference also saved enrollment time and generated a longer utterance, with a nearly unchanged similarity score. These results support manually selected short cuts as an option for this navigation voice.

With the same Q8 model, incremental decoding starting at four or eight frames produced byte-identical WAVs to single-block decoding in all seven cases per mode. All 14 matches included the whole PCM waveform, so speaker scores and readbacks matched in this test.

| Galaxy reference and prompt | Mobile Q8 speaker cosine | BF16 flow speaker cosine |
| --- | ---: | ---: |
| Navigation, full | 0.7306 | 0.7544 |
| Navigation, short | 0.7531 | 0.7758 |
| Short right turn, full navigation reference | 0.5763 | 0.5614 |
| Short left turn, full navigation reference | 0.6786 | 0.6257 |
| Expressive, full | 0.7671 | 0.7386 |
| Expressive, short | 0.7663 | 0.8007 |

BF16 flow conserved the navigation readback, improved the score for the longer navigation sentence, and lowered the scores for both short turn requests. Its shorter expressive reference also scored higher and its full expressive reference scored lower. The desktop and Galaxy runs together support keeping the installed mobile Q8 default while comparing specific references and sentences. Raw test recordings and generated outputs are stored locally for audition.

## Reproduce locally

Use Python with NumPy and sherpa-onnx, FFmpeg, the pinned Pocket GGUF files, a SenseVoice INT8 directory, and a WeSpeaker ResNet34 LM ONNX model. On Windows use a `tts-cli` with UTF-8 argument handling. Create a private JSON array under `.work/` with each case's filename-safe `case`, local `reference` path, `short_seconds`, and pre-normalized Japanese `text`. Relative reference paths resolve from that file. The voice recordings, generated WAVs, logs and per-sample readbacks belong in local ignored directories. [Native build and text preparation notes](../experiments/pocket/README.md)

```powershell
python experiments/pocket/quality_matrix.py --cli .work/tools/tts-cli-utf8.exe `
    --backbone .work/pocket-model/pocket-tts-ja-q8_0.gguf `
    --codec .work/pocket-model/codec-q8_0-lm-q8_0.gguf --plan .work/cases.json `
    --asr .work/sensevoice --speaker .work/speaker.onnx --output .work/quality-mobile
```

Use the same plan with `--codec .work/pocket-model/codec-q8_0.gguf --temperatures 0.3 --output .work/quality-bf16-flow` for the paired flow precision comparison. Use a fresh output directory for every run. [Local measurement script](../experiments/pocket/quality_matrix.py)
