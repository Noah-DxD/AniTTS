# AniTTS v0.9.1 · HERE WeGo navigation

AniTTS can now prepare Japanese guidance in the wording WeGo actually sends, learn successful instructions locally and buffer uncached speech. **If WeGo is silent, turn off 3D spatial audio in WeGo’s voice options.** Spatial playback remains unresolved.

## Set up navigation

1. Select your engine, voice and speech settings. In **Navigation**, choose **HERE WeGo Japanese** and **Generate selected categories**. Essential coverage offers 19 complete phrases and 13 clips, including observed turns and related variants. Generic Japanese, OsmAnd Japanese and imported instructions are also available.
2. Use **Review prepared pack** to hear the saved phrases and clips while stationary. Optional hybrid matching recognizes kanji, Arabic and full-width metric distances, decimal forms, immediate turns, chained maneuvers and lane wording. It retains complete compatible clauses. Uncertain matches go to full synthesis. Named clips still need review.
3. For automatic reuse, open **Learning and request history**. Enable **Save detailed navigation text locally** and **Learn completed Japanese instructions**. Review the HERE-only history, listen to recordings and prepare selected or repeated misses. Completed speech can be promoted without generating it again. Live speech interrupts preparation.
4. Choose **Settings → Playback**. Progressive remains the default. Fully buffered waits for the entire instruction. Adaptive measures incoming speech and holds slow requests until complete. Cached recordings bypass the wait.

**Privacy**

History and learning are off by default. Exact instructions and timestamps can reveal locations. The app keeps up to 200 request records outside Android backup. Diagnostic logcat events omit text. Exporting private text requires a separate choice. Clearing history leaves learned audio, prepared audio, preparation plans and exported files under separate controls.

## Galaxy S25 Ultra results

- In a stationary WeGo simulation, neither of the first two Fish requests hit cache. One was cancelled before PCM. After preparing that turn and learning the other, both hit. With spatial audio off and adaptive playback, both reached first PCM in 12 ms. A third unfamiliar named turn missed. These observations cannot establish general route coverage.
- An independent six-cue test improved from four hits to six, with 9 ms median and 19 ms worst repeated first PCM. This was cached delivery.
- The full Essential pack held 6.29 MiB of PCM. Finishing the pack with six entries already present took 167.050 seconds. Direct cached replays reached first PCM in 2 ms median for 19 whole phrases and 10 ms median for 11 compositions. Automatic readback matched only three of these 30 transcripts. Recognition errors and speech errors both affect this screen.
- On a 5.759-second uncached Fish example, warm progressive delivery started at 2.220 seconds with a 7.644-second estimated PCM shortfall. Full and adaptive delivery reduced that shortfall to zero but delayed first PCM to 16.336 and 17.558 seconds. Either policy can be too late for a new maneuver.
- Android file synthesis produced valid mono PCM16 WAV files that MediaPlayer could decode, including with an MP3 extension. Both spatial WeGo callbacks completed in the tested window. Actual spatial audibility and the cause of the reported silence remain unverified. WeGo routing had network available. Independent TTS tests ran offline.
- All ten cold and warm WAVs across the five original configurations matched v0.9.0. No new model, weight change or neural acceleration is included. Automatic readback flagged ambiguous wording on some Japanese samples. **Check distances and directions yourself before relying on prepared speech.**

[Measurements and reproduction](docs/V0.9.1-HERE-COMPATIBILITY.md) · [Japanese patterns](docs/HERE-PATTERNS.md) · [HERE sources and privacy](docs/HERE-SOURCES.md)

## Install or update

Download `AniTTS-v0.9.1-arm64-v8a.apk` and `SHA256SUMS.txt`. Verify the SHA-256 checksum, then open the APK or run `adb install -r AniTTS-v0.9.1-arm64-v8a.apk`. Requires ARM64 and Android 10 or later. This APK uses the v0.9.0 release signing certificate. A debug installation needs an update signed with its own key. Do not uninstall a debug build containing private data to resolve a signature conflict. Model packs and voices are separate. [Setup](README.md#install-the-app-and-a-model) · [Model terms](THIRD_PARTY_NOTICES.md) · [Changelog](CHANGELOG.md)
