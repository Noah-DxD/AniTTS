# Indexed Japanese navigation voices

## Playback-only navigation

In the Android beta, **Switch to Navigation** (or **Set up Navigation** on first launch) unloads the AI engine, pauses offline preparation and disables general Android synthesis while this mode is selected. An approved compatible Maps client can retrieve prepared audio while Navigation is active. If no exact indexed match is ready, Maps handles the miss. Switch back to **Studio** to use general TTS or resume a saved job. The last choice persists.

**Offline setup** is the default. Copy a trusted indexed `.anv` to the phone, then open **Voices → Add from a file**. Choose an available size and check readiness on **Home**. A PC-generated library uses the same path. Playback needs no Studio setup, model or catalog. Keep the original file to change sizes later.

If a [download source](#voice-downloads) is configured, **Voices** also offers catalog installation. File import remains available in **Settings → Open advanced settings**.

### Make a voice on the phone

Open **Studio → Make a navigation voice**. It needs an installed Fish model and a voice profile. It says which one is missing.

1. **Record** the common directions, or everything. Both show the measured or estimated size and the remaining time. Leave the phone on its charger. Pausing, closing the app or a restart keeps every finished recording.
2. **Listen** to each recording to the end, then approve it or discard it. Discarded instructions are recorded again.
3. **Install** adds only approved recordings to the installed library. Existing recordings stay. A compressed library is stored as PCM from then on, so it takes more space.

Guided recording always uses standard Fish, whatever the experimental settings are. Only listen while stationary.

### Make a voice on Windows

[Use the Windows installer and visual pack editor](PUBLIC-BETA.md#make-a-library-on-windows) to generate with CPU or eligible NVIDIA hardware. The separate command-line workflow below has its own prerequisites.

### Make a voice on a PC with one command

Export the voice from AniTTS, put the `.zip` alone in a new private folder and run the same command until it reports a finished `.anv`:

```powershell
python tools/make_voice.py .work/my-voice --set common
```

The recordings are made with Irodori-TTS v5 Small, which needs an NVIDIA GPU with 8 GB. `--engine fish` uses the phones' own voice model instead and needs no GPU. The two never mix: an Irodori library has its own identity, names Irodori as its engine and installs beside a Fish voice of the same speaker. Phones can play an Irodori library but can't add recordings to it.

It records, transcribes the original and the compressed audio, and retries failures. Then it writes offline `Listen-N.html` pages. Approve or reject every recording there and export the decisions. The next run builds a library from approved recordings only. `--again` records new takes for the rest. `--set more` adds about 1,800 lane and two-step wordings to the 260 bundled ones, which takes about an hour to record. An `instructions.txt` in the folder replaces the bundled list. Tool locations are asked for once and remembered in `.work/make-voice.json`.

### Add other wordings to a voice

`tools/rank_voices.py` ranks the instructions of a library by how often routes used them. This records the other wordings of the first 192 and adds them to a copy of the library:

```powershell
python tools/make_voice.py .work/my-voice --wordings --extend old.anv --plan plan.jsonl --limit 192
```

The result is `wordings/voice.anv` in the voice folder. The old library is only read, and all of its recordings stay in the copy. Each new sentence is checked before and after compression and gets new takes until it passes, up to 16. A sentence that never passes is left out and listed. Update the app before importing such a library. Versions without these wordings reject the file. So far these wordings have only been recorded with Irodori.

Without `--wordings` the same options record more takes of the original sentence, with listening pages for approval.

### Set up Irodori

Use only the official [code](https://github.com/Aratako/Irodori-TTS), [model](https://huggingface.co/Aratako/Irodori-TTS-v5-Small), [codec](https://huggingface.co/Aratako/Semantic-DACVAE-Japanese-32dim) and [watermark](https://huggingface.co/Sony/SilentCipher) files, about 8.5 GB with their Python packages. All are MIT licensed. The model card forbids imitating a person without their explicit consent. Its inaudible watermark stays on.

1. Clone the code to `.work/irodori/repo` and check out the commit in `tools/irodori_render.py`.
2. Run `uv sync --frozen --extra cu128` there. This makes a private Python environment.
3. Download the three model repositories with `HF_HOME` set to `.work/irodori/hf`, at the revisions in `tools/irodori_render.py`.

Another location works with `--irodori`. Rendering is offline at 40 steps and full precision, four recordings at a time. It used 7.2 GB and 1.1 to 1.9 s per recording on a laptop RTX 4060. Each new take has a new seed and a clearer reading, such as しゃせん for 車線. Only the prompt changes, never the instruction. Transcription uses several processor cores at once.

`dev.animetts.benchmark.RenderedVoicePack` accepts the finished WAVs. It applies the same level, quality limits, check receipts and Opus settings as the Fish recorder, and ties every check to the exact WAV, text, take and reading.

### Existing Studio profiles

Use **Settings → Open advanced settings → Studio voice packs** for these profile-specific steps.

1. Select the intended voice in **Voices**. In Navigation, **Packs → Export settings for PC recordings** saves the identity for that installation. Keep this file private with the matching voice conditioning. The profile ID can differ between phones.
2. Build the pack on the PC. **Packs → Import voice pack** accepts both ANV2 PCM and ANV3 Opus. A single pack is active per voice. An import checks the complete identity, sizes, index and payload digests, then tries the first compressed recording before replacing the old pack. Only use trusted files.
3. After choosing a file, choose **One per instruction**, **Up to two per instruction**, **Up to three per instruction** or **All recordings**. Only distinct choices are shown. Every choice keeps the same exact instructions. Smaller choices prefer original wording and earlier takes. The dialog shows the stored recording count and installed size. It disables options that exceed shared storage or free space. The selected file must remain readable for verification after preview.
4. Use **Check pack and play a sample** while stationary. The preview does not rotate the next take. Removing a pack leaves its voice profile and other packs in place.

To change the size of a pack imported this way, reimport the original file. Downloaded voices resize in place, see [Voice downloads](#voice-downloads). The app reads the entire input once after preview, verifies even the skipped takes and writes only the selected audio to private storage. This saves installed space. It does not reduce the size of the source file or a download. The previous pack stays usable until the replacement passes verification. A file with a different index after preview is rejected.

### Expanding and reviewing a pack

For a failed recording, isolate its source in a new input list and use `--first-take 2 --takes 1` to try the second deterministic take. Use identical options for staging and checked packing. The default first take is 1. Take numbers must stay within 1–16. Failed audio remains excluded. Automatic checks compare ordinary Japanese integer spellings for metric distances and lane counts and recognize the full reading of キロ before 先 or 進みます. These changes apply only to transcription comparison. Exact lookup keys are unchanged.

The desktop entry point `dev.animetts.benchmark.CombineVoicePacks` takes the exported identity file, a new output file and two or more trusted, previously checked input packs. Each input must use the same voice, settings and codec, and have disjoint instructions. It verifies the files and reuses their original streams. It does not know whether a person reviewed those recordings. Run OpusReview and the transcription check on the result.

For a small private review batch under `.work`, put the pack in `kaoruko.anv`, the OpusReview files under `decoded`, the hex pack digest in `decoded/pack.sha256`, and the final check rows in `decoded-checks.jsonl`. Use Python 3.11+ to run `python tools/listen_bank.py <batch-directory>`. Open the resulting **Listen.html** offline. The file embeds all WAVs and must stay private. Decisions are kept by pack digest in browser storage when available. Export decisions to keep a backup. These decisions never alter the installed pack.

The global pack limit defaults to 512 MiB. Choose a preset or enter 1–32768 MiB. The budget counts installed indexed packs only. Models, legacy prepared audio, learned clips and transient caches are separate. A replacement must fit alongside the other voices and have temporary space for the entire new file plus a 64 MiB free-space reserve. Lowering the limit never discards audio.

If an import is interrupted, the published pack stays in place. At startup the import worker removes unfinished temporary files from its private pack directory before the next import. Playback can read the last installed pack offline during cleanup.

### Compressed export

After staging and reviewing the source WAVs as below, add `--opus true` to the checked `--pack-only true` command and use a distinct output name. FFmpeg with libopus must be on the PC's PATH. No AI inference runs during packing. Source review JSONL records the original PCM hashes. Check the actual compressed output independently in a new directory.

```powershell
java -cp $lib dev.animetts.benchmark.OpusReview .work/manifest.json .work/route-opus.anv .work/decoded
python tools/assess_audio.py --asr .work/sensevoice --bank .work/decoded/decoded.jsonl --results .work/decoded --checks .work/decoded-checks.jsonl
```

ANV3 uses magic `0x414E5633`. Each take adds a big-endian encoded byte length after the original PCM byte length. The following digest covers the encoded payload. Each unique payload is one mono Ogg Opus stream at 96 kbps with 20 ms frames, capped at 1 MiB. Seek offsets count stored bytes. Original duration and playback format remain mono PCM16 at 44.1 kHz. Android uses its platform decoder, a bounded 4 MiB memory cache and the existing prefetch path. Desktop verification uses FFmpeg. The Android instrumentation mode `review-indexed-pack` reads `benchmark-input/voice-settings.json` and `benchmark-input/review.anv` in the app's private files directory and reports decoded count and p95 time without installing the pack or playing speech.

### Optional accelerated Android decoder

The Android build works without extra tools by default. To add the optional ARM64 path, use Python 3.12 or later, CMake 3.31, Ninja and NDK 28.1.13356709. From the project root run the following in PowerShell.

```powershell
python tools/build-opus.py --ndk "$env:ANDROID_HOME/ndk/28.1.13356709"
./gradlew.bat -PfastOpus=true :app:assembleDebug :app:assembleDebugAndroidTest
```

The script verifies the [upstream libopus 1.6.1 source](https://opus-codec.org/downloads/) against its pinned SHA-256 digest. The archive, ARM64 binary and license assets stay under `.work`. The build flag requires both the binary and the license. The APK includes the license in `assets/licenses/libopus.txt`.

Android still extracts the Ogg stream. For the packer's fixed 240-byte mono packets the decoder processes the entire recording in one native call, honors pre-skip and trims to the original duration. Other packet sizes and unsupported formats use the platform path. Every request still checks the payload digest. A cold read reserves its take without holding the library lock during decoding. A removed, replaced, expired or acknowledged offer cannot be published again by an older read.

On the stationary A54, the same 78 recordings had median and p95 uncached read times of 218 and 463 ms with the platform build, and 21 and 36 ms with the accelerated build. The minimum full-clip PCM correlation with the independent FFmpeg readback was 0.9995. These times measure local reads, excluding provider, player and projection delays. They do not measure speech generation.

For private instrumentation only, `review-indexed-pack` accepts `-e exportPcm true` for up to 256 takes. It creates a new `benchmark-input/decoded` directory and refuses to overwrite an existing one. Keep the results private. The separate `exercise-indexed-pack` smoke test needs an empty library, Studio without preloading, a compatible `review.anv` and a larger `comparison.anv` in PCM format. It exercises replacement, budget rejection, preview, acknowledgement and restoration.

## Voice downloads

Navigation mode has three tabs: **Home** (readiness, storage and Maps status), **Voices** (browse, preview, install, resize, update, remove) and **Settings**. An installed voice brings its own identity, so it needs no Studio profile, reference recording or model. Packs that belong to a Studio profile stay in **Settings → Open advanced settings → Studio voice packs** and work as before.

**Sizes.** Essential, Standard, Enhanced and Complete hold up to one, two, three and all takes of every instruction. No size leaves an instruction out. The app shows a size only if the voice has recordings for it, with counts and bytes measured by the publisher.

**Publishing.** The PC tool splits a reviewed ANV3 pack into modules. The first covers every instruction, and each later one only adds takes. It writes the voice list, the modules and a sample to a local folder. It never uploads. Published versions are immutable, so raise `version` for any change.

```powershell
# voice.json: {"name": "…", "description": "…", "version": 1, "minApp": 1, "sample": "右方向です"}
java -cp $lib dev.animetts.benchmark.PublishVoice voice.json reviewed.anv .work/voices
python tools/serve_voices.py .work/voices
```

**Source.** The app reads `catalog.json` over HTTPS from `voice_source` in `strings.xml`, or from the address in **Settings → Open advanced settings**. The built-in value is empty until a host is approved. Debug builds also accept plain HTTP on the phone's own loopback address for tests. Each file is checked against the SHA-256 in the list. The list itself isn't signed, so its integrity rests on HTTPS and the host.

**Installing.** Downloads resume after a drop, a cancel or a restart, and unfinished files expire after a week. The app rebuilds one ANV3 pack from the modules, compares its fingerprint with the list and swaps it in atomically. The previous pack plays until then and survives any failure. Growing a voice fetches only the missing modules. Shrinking it needs no network while its version is current. An update reuses unchanged modules.

**Device test.** `-PtestInstall=true` builds `dev.animetts.uitest`, which installs next to a personal copy and can't be reached by Maps. Instrumentation mode `voice-library` with `-e step <name>` drives the real screens. See `VoiceLibraryProbe.kt` for the steps and their inputs.

**Integrated playback check, 27 December 2026.** The normal debug application ID and the compatible Maps lab client passed three stationary A54 routes after the catalog server was disconnected. Tests called the app's installer and voice selection methods. Two test IDs used distinct takes from the same speaker. The phone played all ten selected recordings from the expected library, including switches in both directions. Two missing instructions used Maps audio. One had already been cached for the old voice. Verify future switches against captured output because an accepted selection alone cannot identify the recording that played. This check covered handset guidance. Projected playback with downloaded voices remains open.

## Shared tools

The desktop generator and Android service share the Fish engine, instruction parsers, wording rules, prepared identity, PCM format and bank reader. Run everything on a PC until you have a reviewed pack. This branch does not require phone access, a Maps modification or a running predictor.

## Build and generate

Use JDK 17, the project's Android SDK and the checked-in wrapper. Work from the repository root. Store voice material, text, archives, checks and traces outside version control. The following PowerShell example uses the ignored `.work` directory.

1. For a production voice, extract `manifest.json` from an existing v1 prepared ZIP for the intended voice on the target installation. The CLI accepts either the whole manifest or its `identity` object. Use standard Fish with the default decoder and transformer, Japanese, 100% speed and pitch. The identity includes the local profile ID, the audio hash, transcript, exact settings string, model revision, backend, synthesis configuration, sample rate, language, speed, pitch, temperature and top-p. Importing the same profile on another installation can change its ID.
2. Extract `conditioning.bin` from the matching AniTTS voice profile export. If absent, use the exact mono PCM16 reference WAV whose file hash appears in the identity. The desktop encoder accepts 8–192 kHz input up to 30 seconds. It uses AniTTS resampling, normalization and reference tokens. A transcoded MP3 has a different hash. For compressed references, use exported tokens.
3. Put exact, complete instructions in a UTF-8 file, one per line. Keep particles, spaces, full-width characters and punctuation. Blank lines and a leading UTF-8 BOM are ignored. `tools/navigation_corpus.py` can prepare input from an authorized local request export. No request logs are required.

```powershell
./tools/fetch-int8.ps1
./gradlew.bat :benchmark:installDist
$lib = 'benchmark/build/install/benchmark/lib/*'
$main = 'dev.animetts.benchmark.VoiceBankKt'
$job = @(
  '--identity', '.work/manifest.json', '--reference', '.work/conditioning.bin',
  '--model', '.work/model', '--input', '.work/route.txt',
  '--work', '.work/renders', '--output', '.work/route.anv',
  '--variants', '4', '--takes', '2', '--workers', '1', '--threads', '4'
)
java -Xmx2100m -cp $lib $main @job --waves .work/listen --metrics .work/timing.json
```

This first command is for benchmarking. Use the staged workflow below for a review gate before publication. The example writes an indexed library, a private `route.anv.jsonl` review list and optional WAVs named by render key. The generator verifies the pinned model manifest before rendering. For an older consumer, add `--legacy .work/originals.zip` to project the original text and first take of each instruction into the existing v1 writer. Its 600-phrase and 192 MiB limits still apply. Use separate output paths.

### CUDA and concurrency

Build with `./gradlew.bat -PvoiceCuda=true :benchmark:installDist` to select the matching ONNX Runtime GPU artifact instead of the CPU desktop artifact. The Android dependency is unchanged. For the tested Windows x64 runtime, put the CUDA 12 runtime, cuBLAS, cuFFT and cuDNN 9 binaries and their dependencies on the process PATH. Verify available VRAM. Keep one worker on a small GPU.

```powershell
$job += @('--cuda', 'dac_decoder', '--device', '0')
java -Xmx2100m -cp $lib $main @job --metrics .work/gpu.json --profile-dac .work/trace
```

`--cuda` accepts a comma-separated subset of `dac_decoder,slow_prefill,slow_decode,fast_prefill,fast_decode`. Other sessions use CPU. CUDA uses cuDNN heuristic convolution selection to avoid exhaustive searches across varying sequence lengths. Missing CUDA provider initialization fails the job. ORT can place individual unsupported nodes on CPU. Inspect the optional ORT DAC trace for `CUDAExecutionProvider` node events. Profiling adds overhead, so disable it for throughput runs. A fully resumed run opens no inference sessions. Use a fresh work directory to force a new measurement.

Each worker owns one FishEngine and prepares the reference prefix once. Increasing `--workers` runs independent sentences in parallel and multiplies model and VRAM use. `--threads` controls intra-op CPU threads per worker. The queue holds task metadata. PCM is bounded to 30 seconds per worker. Desktop synthesis decodes the final acoustic sequence once per segment. Android keeps its streaming schedule.

### Recovery, deduplication and review

- Re-run the same job after a stop. A valid cached recording requires the correct key, length, checksum and signal checks. A partial write or missing receipt is regenerated. Keep one process per work directory.
- `--variants` includes the original and accepts 1–5. `--takes` accepts 1–16 per wording. The generator deduplicates identical rendered sentences across source instructions and gives each take a stable seed. Keys include the full identity, reference file digest, graph selection, rendering version, sentence, take and any changed Fish pronunciation prompt. Reordering or shrinking a list preserves reuse. Different providers can yield different waveforms.
- The signal gate checks duration, clipping, RMS, DC, active samples and edge silence before and after peak normalization. A rejected or repeated waveform gets up to two further seeds. Persistent failures prevent a new bank from replacing the last good one. For manual regeneration, remove the rejected key's PCM and receipt from the two-character cache subdirectory after stopping the generator. Identical settings and seeds can reproduce a bad pronunciation.
- For a speech-recognition gate, generate with `--stage-only true --waves .work/listen` first. This leaves any existing bank unchanged. The optional offline checker uses the same SenseVoice INT8 Japanese model, Sherpa ONNX and NumPy as the existing audio assessment tool. Bank checks read PCM directly and require no FFmpeg subprocess.

```powershell
java -Xmx2100m -cp $lib $main @job --stage-only true --waves .work/listen
python tools/assess_audio.py --asr .work/sensevoice --bank .work/route.anv.jsonl --results .work/listen --checks .work/checks.jsonl
java -Xmx2100m -cp $lib $main @job --pack-only true --checks .work/checks.jsonl
```

The checker writes a new file, verifies each WAV against its PCM digest and returns nonzero on any text mismatch. It preserves decimals, units and direction order during comparison. The packing gate requires one passing row per unique job with matching key, digest and requested sentence. A missing, duplicate, stale or failed row prevents publication. Inspect all recordings with a Japanese speaker before driving. Neither a waveform nor an ASR match establishes safe pronunciation, naturalness or speaker identity.

For repeatable publication, `--pack-only true` requires checks and refuses to run inference. Use the same identity, reference file, GPU selections, variants, take count and work directory as staging. Keep the manifest and reference available. The model weights do not need to be present. A failed check or a missing, stale or corrupt recording stops the operation. To publish a subset, select complete source rows and retain exactly one matching check for each selected unique job. Never relabel a failed check as passing to make a pack.

## Pronunciation and preparation

The application and PC use `NavigationReading.forFish` for Japanese navigation synthesis. The raw source key, chosen wording, and synthesis prompt are distinct. Review JSONL exposes them as `source`, `sentence` and `reading`. Only the prompt changes. Compass cues distinguish the eight bearings, including 北 → きた and 北東 → ほくとう. Directions in names stay intact. Recognized distance units, decimals, lane counts and ordinals, numbered exits and numbered roads receive context-specific readings. For example, 右から２番目の車線 becomes 右からにばんめの車線. Unrecognized numbers are left alone. Continue reviewing complete recordings against the written sentence. Recognition can reject legitimate alternate orthography or accept an incorrect sound.

Existing audio is immutable. Rebuild and replace older banks to correct their sound. Cached desktop renders for changed prompts receive new job keys. Existing prepared v1 recordings remain usable until replaced. For new corrected preparation, the app bypasses unrelated learned or ordinary cached audio.

The previous 90-second whole-sentence timer included model startup and conditioning on a cold worker. A deadline could skip a clip before the complete PCM was saved. The lab timings alone cannot identify every skip. The current budget adds five seconds per UTF-16 code unit up to 300 seconds total. Context clips keep their 45-second budget. The audio caps remain 30 and 12 seconds respectively. The progress result counts timeout skips separately. A live request can still interrupt preparation. The app checks verified PC recordings first. For long sentences, stage and review them on the PC before navigation, then use lookup only.

## Wording and lookup

Maps asks for its exact sentence, and only that sentence finds a recording. What the recording says may be worded differently. `NavigationPhrases` has four more wordings for the common Google Maps instructions, such as `右の方ですよ`, `右方向に進んでね`, `右だよ` and `右に行きましょう` for `右方向です`. It only accepts sentences that it understands completely, and takes the distance, sides, lanes, exit number and order from them. Approach instructions never say that the driver has arrived.

For other recognized instructions, the variation layer preserves the literal prefix and changes a bounded terminal form. It can say `あと３０m先、右に曲がってね。` for `あと３０m先、右折します。`. An instruction containing two turns retains their order and any signal qualifier. Confirmed arrivals can add a brief acknowledgement. Unsupported input receives only verbatim takes. A library may contain the wordings of both layers, so older libraries stay valid.

**Settings → Variety** sets how many wordings take turns: **Simple** always uses the original, **Varied** uses up to three and **Rich** up to five. It applies to the installed library without importing it again. The level is part of the playback scope, so Maps drops the sentences it had prepared and asks again. The setting only matters for instructions that have several wordings in the library.

The selector orders candidates by least recently heard wording, least recently used recording, least recently used style, style order for the situation and take number. Recordings that Maps has prepared but not played count as used styles, so that the instructions ahead don't all sound alike. Close to a turn and in two-step instructions, recordings more than a quarter longer than the original are skipped, and shorter ones come first. History holds 128 deliveries. Failed reads, cancelled lookups and speculative requests leave it unchanged.

In Studio use **Prepare navigation audio → Import prepared audio (.zip or .anv)**. Select **Navigation library** spoken dialogue with the matching Fish voice. The existing UID-based navigation caller check still applies. A bank is a complete replacement for that profile. The shared pack budget also applies here. Allow room for the entire new file alongside the current one plus 64 MiB of free space. Import checks the identity, index digest and exact 64-bit size before streaming the payload, checks every unique recording, then replaces the old file atomically. No whole-library memory allocation is needed. The separate learned cache and legacy ZIP limits still apply. Clearing prepared audio or deleting a voice removes its bank. The v1 export path remains a separate exact-phrase cache.

The worker starts from the actual original request whenever a matching dialogue bank is present. It requires the complete identity and an exact source match. It checks the entire chosen PCM before emitting the first chunk. On a miss, corruption or incompatible settings, the existing original-text path handles the request. Without a bank, v1 dialogue behavior remains available.

## Predictive integration contract

Use this route adapter when the owner knows the actual cue order. For the existing lookup-only provider, use the separate offer and acknowledgement API below.

1. Open a validated bank with `NavigationLibrary.open(file, expected)`. Create one `PredictiveNavigation(bank, clockMs)` per active bank using a monotonic millisecond clock. Discard the adapter when the bank or voice identity changes.
2. Call `begin(generation)` on route start and reroute. Generations increase strictly. Previous reservations are invalidated.
3. Call `anticipate(generation, ordinal, exactSource, deadlineMs, context)` for up to 32 cues. Use a distinct increasing ordinal for each announcement, including advance and immediate guidance on the same step. Context is optional. This probes the index without choosing audio. Repeating the same reservation is idempotent.
4. Only when navigation confirms the actual cue, call `confirm(generation, ordinal, actual, identity)` off the UI thread. The adapter checks the route, deadline, order, exact wording and identity. Successful results carry a take and verified PCM. A stale, repeated, changed, damaged or expired request returns null. Use the original guidance fallback. The adapter never starts playback. The caller retains responsibility for cancellation after the return and audio focus.

A valid confirmation retires **every** ordinal up to and including that event, even without a reservation, after a miss, on expiry or on a read failure. Wrong-generation or wrong-identity events do nothing. Failed speculation alone cannot advance the route. Confirmation is the route player's decision to play. Never call it to populate a cache.

## Phase 10 preloading

The Android beta exports a read-only playback provider at `dev.animetts.predictive`. The client is separate. External calls require Navigation mode, the expected client package and the signing certificate explicitly accepted on Home. See [client setup and limitations](PUBLIC-BETA.md#maps-and-android-auto). The beta does not register a background predictive speech generator.

**PC input.** Use `--input-format phase10` with `--input .work/phase10-preload.tsv` in place of the plain instruction file in the example. The first line must be `lookup` or `prepare`. The PC only reads the list. It accepts 1–32 unique rows up to 160 UTF-16 code units each and 32 KiB total. Each row is the first 16 lowercase hex characters of the SHA-256 of the raw UTF-8 text, a tab and the unmodified text. Spaces, repeated punctuation, width and units matter. Keep the list local. For large PC jobs use the default plain lines format.

**Provider integration.** Run these methods off the UI and player threads. They do not initiate synthesis or wait for the model worker.

1. For `scope`, call `Runtime.libraryScope(100)`. A null result means no compatible indexed voice. Use Navigation mode, normal speed, and the active library’s identity. The selected bank may come from Fish or Irodori. Playback needs no downloaded weights. The returned index digest binds the voice, settings, model, exact keys and audio digests. Treat the value as opaque. If the provider also serves v1, bind the library digest to its existing scope and validate both before passing the digest to the engine.
2. For `lookup`, call `Runtime.preloadLibrary(raw, speed, scope)`. This works before any plan, including generation zero. A miss returns null. On a hit, expose the verified mono PCM16 little-endian bytes through the existing restricted, read-only URI mechanism. Return `hit`, `scope`, `uri`, `bytes` as a Long, `rate` as an Int and an additional opaque `token`. The provider owns URI lifetime, caller checks and file cleanup. Repeated downloads return the same offer. Retain the exact key, token and scope alongside the cached file.
3. Let the active route plan take priority. Check the latest scope, raw key and route validity before starting playback. Drop stale entries, and use the existing fallback on misses. The client continues to own route cancellation and its 2.1-second scope freshness check.
4. After the player actually starts that offer, send a single asynchronous `played` callback with raw text, speed, scope and token. The provider calls `Runtime.confirmLibraryPlayback(raw, speed, scope, token)`. Only success consumes a take. Discard the played client entry and fetch again for a fresh variation. A download, interrupted preparation or cancelled selection must never acknowledge. Missing, duplicate, expired or mismatched tokens return false. The engine retains up to 512 tickets without retaining their audio. A ticket ends ten minutes after the last `lookup` for its instruction, so a client that asks again before the end keeps the same offer. Opening the URI does not extend it. The client-facing scope also includes a per-activation ID. A provider restart, a voice swap to another bank or even replacement with an identical bank invalidates outstanding tickets. The pack digest remains stable. Refresh cached offers when the scope changes. Opening a stale URI cannot issue a ticket.

The existing bridge has no acknowledgement. It can use exact playback with stable offers today once the provider binds these methods. Automatic rotation for that bridge requires the callback above. The direct TTS path has its own delivery point. Do not confirm both paths for the same audio.

## ANV2 file layout

All integers use Java DataOutput big-endian representation. Text fields marked UTF use `writeUTF` modified UTF-8 with a 16-bit byte length. Audio is little-endian mono PCM16 at 44,100 Hz.

| Region | Contents |
| --- | --- |
| Header | ASCII ANV2, int32 index length, 32 raw SHA-256 bytes of the index |
| Index prefix | int32 UTF-8 JSON byte length, v1 identity JSON, int32 source count |
| Per source | Exact source UTF, int32 number of recordings, followed by its recording rows |
| Per recording | Style name UTF, full spoken sentence UTF, int32 take starting at 1, int32 PCM bytes, 32 raw PCM SHA-256 bytes |
| Payloads | Each unique PCM once, in first-digest order. Repeated digests must represent the same text and take |

The reader bounds the index to 16 MiB and 100,000 rows, derives offsets in 64 bits, validates the wording allowlist, detects duplicate/conflicting takes and requires an exact file length. Import fully verifies the staged file before atomic replacement. Warm reads use an exact-text map and a single seek. Checksums detect corruption. Only import trusted packs, since the format does not authenticate the publisher.

## Verification

Run the following from the repository root. The scale command uses synthetic signals and removes its own temporary directory. It measures the index, disk path and restart handling independently of Fish.

```powershell
$env:FISH_MODEL_DIR = (Resolve-Path .work/model).Path
# Optional. Set this to a private, reviewed ANV3 pack to include the real-library round trip.
# $env:ANITTS_LIBRARY = (Resolve-Path .work/kaoruko.anv).Path
# Opt into the full streaming test on a PC with at least 5 GiB free in its temp directory.
$env:ANV2_LARGE_TEST = '1'
./gradlew.bat :app:testDebugUnitTest :app:testReleaseUnitTest :benchmark:test :probe:testDebugUnitTest :probe:testReleaseUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
python -m unittest discover -s tools -p 'test_*.py'
java -Xmx2100m -cp $lib dev.animetts.benchmark.VoiceScaleKt .work/scale 10000 4
```

See [desktop measurements](voice-library-benchmarks.md) for the actual test conditions, storage and timings.
