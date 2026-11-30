# Pocket Mimi incremental PCM

Pocket FlowLM produces one 32-value acoustic frame every 80 ms of output. The pinned codec.cpp runner leaves `streamable` false for this family, so `stream_chunk_ms` alone gives one PCM callback per complete text segment. The public `codec_audio_lm_get_generation` and `codec_audio_lm_decode_generation` calls can export and decode an in-progress frame prefix without changing the generator's state. [FlowLM](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/common/audio_lm_family_flow.cpp) · [Public codec API](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/include/codec_audio_lm.h)

The Pocket Mimi decoder uses causal attention, left-padded convolutions and right-cropped transposed convolutions. When it receives a growing prefix, PCM from earlier decoded frames can be emitted once, with later calls sending only new samples. The experimental helper uses the same decoder and preserves the base generator, sampling and termination. It requires mono 24 kHz and 1,920 samples per frame. Single-segment requests preserve sample order without overlap. Multi-segment requests keep the normal path so codec.cpp can still shape segment boundaries. [Decoder source](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/src/models/pocket_mimi.cpp) · [Prefix helper](streaming_prefix.h)

## Decoder parity

The Windows release CPU DLL and Pocket Q8 codec GGUF produced bit-identical PCM across a 96-frame seeded synthetic sequence and each tested prefix of 4, 8, 12, 20, 28, 40 and 60 frames. Resetting decode context with a 33-frame lookback changed 91,286 PCM16 samples of the compared tail, with a peak difference of 1,846 PCM16 counts. The experiment retains the full left prefix. [Reproducible decoder probe](streaming_decoder_probe.py)

```powershell
python experiments/pocket/streaming_decoder_probe.py `
  .work/pocket-bin/codec-v0.1.0-bin-windows-x64-cpu/bin/codec.dll `
  .work/pocket-model/codec-q8_0-lm-q8_0.gguf --frames 96
```

The probe needs NumPy. It emits timing and numeric comparison data, and writes no audio files. `--latents` accepts an optional local float32 NumPy array shaped `[frames, 32]`. A cold decode time is the first tested call at that frame count in a loaded decoder.

## Host end-to-end smoke test

The Windows CPU smoke test used four threads, one resident native session, seed 42, the same full reference conditioning within each prompt, and the same Q8 backbone and codec for each schedule. Every streaming pass matched its whole-decode waveform sample for sample. Nominal playback lateness measures how far a callback arrived after the available PCM would have played, assuming playback starts at the first callback. It excludes audio-device buffering and Android scheduling. These are single host samples.

| Request | Schedule | First PCM | Total | PCM callbacks | Nominal lateness |
| --- | --- | ---: | ---: | ---: | ---: |
| Navigation | Whole decode | 2.029 s | 2.029 s | 1 | 0 ms |
| Navigation | 4 frames, then final | 0.427 s | 1.537 s | 2 | 790 ms |
| Navigation | 8 frames, then final | 0.698 s | 2.510 s | 2 | 1,173 ms |
| Navigation | Progressive from 4 frames | 0.351 s | 2.497 s | 6 | 0 ms |
| Navigation | Progressive from 8 frames | 0.471 s | 3.099 s | 6 | 0 ms |
| Expressive | Whole decode | 1.610 s | 1.610 s | 1 | 0 ms |
| Expressive | 4 frames, then final | 0.386 s | 1.579 s | 2 | 873 ms |
| Expressive | 8 frames, then final | 0.346 s | 1.373 s | 2 | 386 ms |
| Expressive | Progressive from 4 frames | 0.361 s | 2.256 s | 6 | 0 ms |
| Expressive | Progressive from 8 frames | 0.349 s | 2.593 s | 6 | 0 ms |

A single early block left a long gap. Progressive decoding supplied enough audio to cover processing between callbacks in these runs, with more total work from re-decoding the earlier frames. The four-frame cadence advances by `max(8, previousFrames / 2)` to space out later decoding calls.

## Galaxy S25 Ultra standalone comparison

On the Galaxy ARM64 CPU with six threads and seed 42, the progressive cadence emitted four frames first and produced byte-identical WAVs for all seven matches against whole decode. Nominal playback lateness was 0 ms in all seven standalone passes. For the warm navigation prompt with full reference conditioning, first PCM fell from 1,574 to 224 ms, with six callbacks and 4.64 seconds of output. Completion rose from 1,574 to 2,548 ms, with a real-time factor of 0.55. A first-time navigation voice still spent 2,712 ms on reference encoding. The standalone timings exclude Android TTS client and audio-device buffering.
