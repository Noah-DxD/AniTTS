# Fun-CosyVoice3 and VoxCPM2 experiments

Both candidates use standalone CPU runtimes. Desktop screening used the existing Japanese navigation instruction with a 320-metre distance and a right turn, and the expressive dialogue from the v0.4 comparison. Each condition used its matching authorized WAV and transcript, seed 42, four inference threads and the same Japanese target text as the existing comparison. The full navigation reference was 18.6 seconds and the full expressive reference was 18.3 seconds. The short navigation reference used the established 6.6-second cut and matching transcript prefix. The test read only local model and reference paths. Original references, AI-generated WAVs, transcripts and detailed logs are private local artifacts.

## Runtime and model packs

| Candidate | Measured pack | Storage | Output |
| --- | --- | ---: | --- |
| Fun-CosyVoice3 0.5B | Q4_K reinforcement-trained talker, Q8_0 flow, F16 HiFT, F16 speech tokenizer, F16 CAMPPlus, voice bank | 1,285,471,040 bytes | 24 kHz mono |
| VoxCPM2 | Single-file Q4_K CrispASR export | 1,689,498,432 bytes | 48 kHz mono |

The CrispASR CPU build is v0.8.55 at `0e591b2409e47824a242baae80255d150e9aa0a9`. The Windows x86-64 CPU ZIP SHA-256 is `f3b9643b7874e66cd366cda81d37d101677f18ab6e3a3255ff65dae19a439740`. The ARM64 distribution is a shared-library archive with its public C session API. Its SHA-256 is `1070d679c34597c7bfbf6c710933379f22f742e4c393d66ab4bfa06e90ad3bad`. Verify model pack revisions and file sizes against the model cards and use the exact companion files. [CrispASR release](https://github.com/CrispStrobe/CrispASR/releases/tag/v0.8.55) · [Fun-CosyVoice3 pack](https://huggingface.co/cstr/cosyvoice3-0.5b-2512-GGUF/tree/aa0ea5eb7279bcf54668bcbaa7348019de7d7178) · [VoxCPM2 pack](https://huggingface.co/cstr/voxcpm2-GGUF/tree/fb5f9e6c592f86638e474b7076ac684e0491d854)

| Measured model file | SHA-256 |
| --- | --- |
| `voxcpm2-q4_k.gguf` | `502efe74f6a59c370b3abf5a3fcfd7c3955ca6c167b411c8aee3977e9e46c079` |
| `cosyvoice3-llm-rl-q4_k.gguf` | `6f70770750c3f302a6b1732fc9a02d97f33d86aa77282e46237cff3c55510d60` |
| `cosyvoice3-flow-q8_0.gguf` | `ab264405ca243baf9aa2f2f26959d213d3e3ca9fb204db2a0b582ed2ca243d86` |
| `cosyvoice3-hift-f16.gguf` | `6df249e52901714f30f9bb163ff47cedfa56f6df3385567b657610eeb8b8cfd3` |
| `cosyvoice3-s3tok-f16.gguf` | `12d6b5761e9d2efbc905f8b5ddecc6dc34371c928fbbe30cf52d900c0fb27f7e` |
| `cosyvoice3-campplus-f16.gguf` | `f3243551ace3dd0cc73844e2edfd94feea89d2668dad79bcfc9f5800b376c334` |
| `cosyvoice3-voices.gguf` | `73b5cac894d8e715d418d0228d2878ad6e836a809ccb85799ff08ae5f63ac6a2` |

The upstream models use Apache 2.0. The CrispASR archive supplies its MIT license and a separate third-party notices file. The experimental probe consumes the external runtime and model packs locally. [Fun-CosyVoice3 model card](https://huggingface.co/FunAudioLLM/Fun-CosyVoice3-0.5B-2512) · [VoxCPM2 model card](https://huggingface.co/openbmb/VoxCPM2)

OpenBMB's Android app uses a separate 2.83 GB pair with a Q4_K_M BaseLM and F16 Acoustic pack. Its setup supports a local custom voice reference. The benchmark here uses the smaller CrispASR conversion and measures its CPU execution. The Android archive contains the GGML CPU backend. QNN, GPU and Hexagon performance remain unmeasured for these packs. [OpenBMB Android model instructions](https://github.com/OpenBMB/MiniCPM-V-Apps#28-voxcpm2-gguf-files-text-to-speech)

The app's pinned codec.cpp also supports Fun-CosyVoice3 with a different two-file conversion. Its reference path combines speech tokens, mel and a speaker vector. Its documentation describes decoding overlapping windows with `codec_decode`, right context, and a crossfade. Each window recomputes reference flow conditioning. The pinned CrispASR ABI provides watermarked PCM callbacks per **sentence**. A short navigation sentence can therefore take the entire synthesis time before the first callback. Neither route has demonstrated continuous sub-sentence delivery here. A smaller 946 MB CrispASR pack is available with a Q4 speech tokenizer. The converter documents some reference-token drift for that tokenizer, so this pass used F16 for enrollment. [Pinned codec.cpp model guide](https://github.com/mybigday/codec.cpp/blob/c82abc2498bd5931289e6719548310032887c647/docs/models/cosyvoice.md) · [CrispASR streaming contract](https://github.com/CrispStrobe/CrispASR/blob/0e591b2409e47824a242baae80255d150e9aa0a9/docs/streaming.md#streaming-synthesized-audio-out)

## Windows CPU screening

Measurements used an AMD Ryzen 5 5600X. Start timestamps include process initialization, local weights and enrollment. RTF in this table is wall time divided by PCM duration. Peak memory is the Windows process peak working set. Audio scores use local WeSpeaker cosine against the corresponding full reference, and SenseVoice Japanese readback. A recognition error in a turn or distance requires listening review. Naturalness and emotional expression require listening too.

| Candidate and input | Cold first PCM | Wall time | Audio | RTF | Peak working set | Speaker cosine | Japanese readback |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| Fun-CosyVoice3, full navigation | — | 150 s timeout | — | — | 1.36 GiB | — | No PCM |
| Fun-CosyVoice3, short navigation | 90.78 s | 90.92 s | 4.32 s | 21.05 | 1.38 GiB | 0.8458 | The recognizer garbled the distance, signal and turn. |
| VoxCPM2, full navigation | 43.38 s | 43.80 s | 4.48 s | 9.78 | 4.05 GiB | 0.8785 | 320 metres and the signal recovered. The recognizer changed the right-turn word. |
| VoxCPM2, short navigation | — | 100 s timeout | — | — | 2.62 GiB | — | No PCM |
| VoxCPM2, full expressive | 118.96 s | 119.49 s | 5.12 s | 23.34 | 3.52 GiB | 0.7713 | The second sentence was recovered. The recognizer garbled the evening-sky word. |

An initial full-reference expressive CosyVoice3 run emitted bytes at 87.73 s. Its raw Windows capture was discarded because the test had yet to handle the stdout byte conversion. A repeat with corrected capture hit 150 s. The first corrected CosyVoice3 comparison therefore uses the short navigation reference. Cold results can include desktop background load and process initialization and should be treated as screening runs.

Fun-CosyVoice3 stays at the desktop research stage. The tested pack takes over 90 seconds to deliver a 4.32-second navigation instruction with an ambiguous readback. The short-clone speaker score warrants private listening but provides insufficient evidence for the Galaxy promotion gate or app integration. VoxCPM2 has a higher navigation speaker score in this screen and the official Android runtime route described above. Correct identification of the turn and practical warm latency remain app integration gates.

On the full VoxCPM2 navigation run, the runtime reported 14.39 s of reference VAE encoding, 2.10 s of reference latent encoding, 1.92 s of transformer prefill, 18.60 s for 27 autoregressive steps and 3.71 s of waveform decoding. Reusing the encoded reference could remove some cold work. The AR loop and waveform decode alone already exceeded the audio duration several times on this host.

Windows capture uses the pinned CLI's raw s16le stdout. The Windows build expands LF bytes to CRLF through its text-mode descriptor. Correct the expansion before interpreting the samples. For VoxCPM2, the repaired capture contained exactly the runtime-reported 215,040 samples. The Android probe writes WAV in binary mode. The test's visibly labeled AI-generated samples retain the runtime audio watermark. CLI test timing excludes synthesis of the spoken disclosure prefix.

For listening samples, direct file output avoids the Windows stdout conversion. Set `$cli`, `$model`, `$referenceWav`, `$transcriptPath`, `$promptPath` and `$outputWav` to local paths. Choose an output filename marked `AI-generated`.

```powershell
$transcript = (Get-Content -LiteralPath $transcriptPath -Raw -Encoding utf8).Trim()
$prompt = (Get-Content -LiteralPath $promptPath -Raw -Encoding utf8).Trim()
& $cli --backend voxcpm2-tts -m $model --gpu-backend cpu -t 4 --seed 42 `
    --voice $referenceWav --ref-text $transcript --i-have-rights `
    --tts $prompt --tts-output $outputWav
```

The default CLI prepends its spoken AI disclosure in the neutral voice. For a visibly labeled private timing or pronunciation trial, use `--no-spoken-disclaimer --accept-marking-responsibility` to exclude that extra utterance. Keep the watermark enabled. [Pinned CLI reference](https://github.com/CrispStrobe/CrispASR/blob/0e591b2409e47824a242baae80255d150e9aa0a9/docs/cli.md)

## Galaxy standalone probe

The ARM64 probe uses the published runtime, an explicit local backend and model path, and the WAV plus its transcript through the native API. It checks the reference setter's return code. CrispASR's `is_custom_voice` query identifies the Qwen3-TTS CustomVoice checkpoint family. VoxCPM2 can accept a reference and still return zero for that query. VoxCPM2 can encode the reference lazily on the synthesis path. Set `CRISPASR_VOXCPM2_BENCH=1` for additional stage diagnostics. The probe opens the session and sets the voice once, then repeats the same utterance in the same session. The session open and voice setter timers measure API calls. Work deferred until synthesis counts toward first PCM and generation time. The probe reports callback count and peak process resident memory. [CrispASR Rust binding declarations](https://github.com/CrispStrobe/CrispASR/blob/0e591b2409e47824a242baae80255d150e9aa0a9/crispasr-sys/src/lib.rs)

The Galaxy S25 Ultra ran the VoxCPM2 Q4_K pack on four CPU threads with the full navigation WAV and exact transcript. Session open took 108 ms and the reference setter returned success in 7 ms. The two requests produced identical 48 kHz mono WAVs, each 4.64 s long.

| Pass | First PCM | Synthesis time | RTF | PCM callbacks |
|---|---:|---:|---:|---:|
| First request | 47.737 s | 47.739 s | 10.29 | 1 |
| Second request | 52.345 s | 52.346 s | 11.28 | 1 |

Peak RSS was 3,901,436 KiB (3.72 GiB). The phone battery reading moved from 31.5 °C before the initial launch to 32.2 °C after both requests. Whole-device charge decreased by 14.7 mAh over that interval while connected over USB. Thermal status was 0. SenseVoice recovered the distance and signal and failed to identify the right turn, consistent with the desktop screening. Cosine to the matching full reference was 0.8661. The tested route stays outside AniTTS because warm generation exceeds playback duration by more than eleven times and the turn requires listening review. The standalone probe measures CPU behavior and callback delivery. Android audio playback and accelerated model execution were outside the run.

Build on Windows with Android NDK r28b. Set `$kit` to the extracted `crispasr-android-arm64-v8a` folder, `$llvm` to the NDK's `toolchains\llvm\prebuilt\windows-x86_64` folder and `$stage` to a new local staging directory. The archive has a `libwhisper.so` convenience symlink. The probe links `libcrispasr.so` directly and requires these four CrispASR libraries and the NDK's ARM64 `libomp.so`.

```powershell
$runtime = Join-Path $stage 'runtime'
New-Item -ItemType Directory -Force -Path $runtime | Out-Null
foreach ($lib in 'libcrispasr.so', 'libggml.so', 'libggml-base.so', 'libggml-cpu.so') {
    Copy-Item -LiteralPath (Join-Path $kit "lib/$lib") -Destination $runtime
}
Copy-Item -LiteralPath (Join-Path $llvm 'lib/clang/19/lib/linux/aarch64/libomp.so') -Destination $runtime
& (Join-Path $llvm 'bin/aarch64-linux-android28-clang.cmd') -O2 -Wall -Wextra -Werror `
    -I (Join-Path $kit 'include') .\experiments\candidate-tts\candidate_bench.c `
    -L $runtime -lcrispasr -lm -o (Join-Path $runtime 'candidate_bench')
if ($LASTEXITCODE -ne 0) { throw 'ARM64 probe build failed' }
```

Prepare `case-nav/source.wav` as PCM16, 24 kHz mono, and `case-nav/transcript.txt` and `case-nav/prompt.txt` as UTF-8 without a BOM. With `$stage`, `$runtime`, and `$voxModel` pointing to the local files, run the following from PowerShell. Use the shared reference and prompt files for meaningful comparisons. To test CosyVoice3 with this probe, stage its six companion files together and substitute `cosyvoice3-tts` and the RL talker filename in the probe invocation.

```powershell
$remote = '/data/local/tmp/anittts-v05-vox'
adb shell mkdir -p "$remote/runtime" "$remote/case-nav"
Get-ChildItem -LiteralPath $runtime -File | ForEach-Object {
    adb push $_.FullName "$remote/runtime/$($_.Name)"
    if ($LASTEXITCODE -ne 0) { throw "Could not stage $($_.Name)" }
}
Get-ChildItem -LiteralPath (Join-Path $stage 'case-nav') -File | ForEach-Object {
    adb push $_.FullName "$remote/case-nav/$($_.Name)"
    if ($LASTEXITCODE -ne 0) { throw "Could not stage $($_.Name)" }
}
adb push $voxModel "$remote/voxcpm2-q4_k.gguf"
if ($LASTEXITCODE -ne 0) { throw 'Could not stage VoxCPM2 weights' }
adb shell 'cd /data/local/tmp/anittts-v05-vox && chmod 700 runtime/candidate_bench && LD_LIBRARY_PATH=$PWD/runtime timeout 180 runtime/candidate_bench voxcpm2-tts voxcpm2-q4_k.gguf case-nav/source.wav case-nav/transcript.txt case-nav/prompt.txt 4 2 vox-nav --authorized-reference'
adb pull "$remote/vox-nav-0-AI-generated.wav" $stage
adb pull "$remote/vox-nav-1-AI-generated.wav" $stage
```
