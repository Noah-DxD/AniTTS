# HERE WeGo Japanese guidance and local requests

## What we know

The Galaxy S25 Ultra owner reported **one complete WeGo instruction** with AniTTS v0.9.0. The [Japanese profile and pattern guide](HERE-PATTERNS.md) distinguishes this observed turn-plus-lane instruction and three additional simulation patterns from the authored variants. Their count cannot establish WeGo coverage.

| Source | Evidence and limits |
|---|---|
| [HERE WeGo support](https://help.here.com/faq/routing_and_navigation/) | WeGo uses system speech capabilities and lists Japanese. A request identified as coming from the installed WeGo package provides direct evidence of its wording. |
| [HERE SDK voice guidance](https://docs.here.com/here-sdk/docs/android-navigation-voice-guidance) | A developer's app receives localized `EventText.text` during guidance. Settings include language, units, timing and optional landmark cues. Lane recommendations can appear in distance notifications. The ordinary Android example calls `speak()`. |
| [Routing API v8](https://docs.here.com/routing/docs/routing-v8-guidance) | The API returns structured actions along a route. [Display instructions](https://docs.here.com/routing/docs/routing-v8-instructions-display) can be [localized](https://docs.here.com/routing/docs/routing-v8-language-preferences). These responses do not establish the spoken wording or grouping received from WeGo. |

## Spatial audio

The owner heard Fish guidance with WeGo spatial audio disabled and reported silence when it was enabled. **Disable spatial audio in WeGo if guidance is silent.** The cause of the silence remains unresolved. [Galaxy measurements](archive/V0.9.1-HERE-COMPATIBILITY.md) include WeGo simulation with both settings and independent Android file validation.

The reported listener and filename resemble HERE's public [Android spatial example](https://github.com/heremaps/here-sdk-examples/blob/53d3fb7f6afb614497f6b1a8a323f2bda8231066/examples/latest/navigate/android/Java/SpatialAudioNavigation/app/src/main/java/com/here/spatialaudionavigation/SpatialAudioExample.java#L80-L156). That example calls `synthesizeToFile()` for a temporary `temp_audio_cue*.mp3` path. Its completion listener schedules playback and reads duration with `MediaMetadataRetriever`. The [sample player](https://github.com/heremaps/here-sdk-examples/blob/53d3fb7f6afb614497f6b1a8a323f2bda8231066/examples/latest/navigate/android/Java/SpatialAudioNavigation/app/src/main/java/com/here/spatialaudionavigation/AudioPlayerManager.java#L46-L104) uses `MediaPlayer` with channel volume control. The listener is registered after the file request in that example. The exact call order, timing constraints, output format expectations and player in the installed WeGo app remain unknown.

Android's [file synthesis implementation](https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/speech/tts/FileSynthesisCallback.java) writes a WAV header at completion. AniTTS supplies PCM through [SynthesisCallback](https://developer.android.com/reference/android/speech/tts/SynthesisCallback) regardless of filename. For file requests, [onDone](https://developer.android.com/reference/android/speech/tts/UtteranceProgressListener#onDone(java.lang.String)) indicates the file has been written. It cannot confirm later playback by the client. A slow generation can delay a player that waits for a complete file even if the first PCM arrives early. A successful independent file probe establishes Android file and decoder behavior only.

## Japanese resources and simulation

The [language list](https://docs.here.com/here-sdk/docs/android-navigation-voice-guidance) identifies `voice_package_ja-JP` under `voice_assets`. The [SDK packaging guide](https://docs.here.com/here-sdk/docs/android-key-concepts) places voice files in the Navigate edition. The documented interface supplies text. We found no documented public template export or specification for internal grammar rules or dictionaries. The Japanese package format remains unverified.

HERE publishes [example code under Apache 2.0](https://github.com/heremaps/here-sdk-examples/blob/53d3fb7f6afb614497f6b1a8a323f2bda8231066/LICENSE). The [SDK requires separate access](https://docs.here.com/here-sdk/docs/android-get-started). [HERE Platform Terms](https://legal.here.com/us-en/terms/here-platform-terms) restrict SDK and content use according to the applicable plan. We found no permission to redistribute a standalone voice package or extracted template library. AniTTS includes no HERE code, SDK package, extracted assets or route dataset.

No licensed Navigate package and credentials were supplied for this work. No SDK simulation was run. For an authorized private SDK test, use HERE's [navigation guide](https://docs.here.com/here-sdk/docs/android-navigation) and [location simulator example](https://github.com/heremaps/here-sdk-examples/blob/53d3fb7f6afb614497f6b1a8a323f2bda8231066/examples/latest/navigate/android/Java/Navigation/app/src/main/java/com/here/navigation/HEREPositioningSimulator.java#L35-L67). Before setting the route, choose [JA_JP](https://github.com/heremaps/here-sdk-examples/blob/53d3fb7f6afb614497f6b1a8a323f2bda8231066/examples/latest/navigate/android/Java/Navigation/app/src/main/java/com/here/navigation/LanguageCodeConverter.java) and metric maneuver notifications. Feed simulator updates into the navigator and compare its event text across fixed routes and guidance settings where permitted. Label those results as SDK simulation, separately from WeGo requests and independent probe calls.

## Prepare a private list of observed requests

**Instructions and timestamps can reveal your location.** The desktop tool is optional. For on-device use, review and prepare instructions directly in **Navigation → Learning and request history**. For the desktop tool, enable **Save detailed navigation text locally**, collect requests while stationary and choose **Export diagnostics → Include private navigation text**. Use private storage outside shared or synced folders. Delete exported copies separately after use.

From the project directory, place the JSON file in the ignored `.work` directory and run Python 3.9 or later.

```sh
python tools/navigation_corpus.py .work/requests.json .work/instructions.txt
python tools/navigation_corpus.py .work/requests.json .work/repeated-misses.txt --misses-only --minimum 2
python -m unittest discover -s tools -p test_navigation_corpus.py
```

The [offline tool](../tools/navigation_corpus.py) filters by exact `caller` and `language`, defaulting to `com.here.app.maps` and `ja-JP`. Change these with `--caller` or `--language` for separate datasets. It prints aggregate counts only. Hits count completed requests. Cancelled and failed requests with detailed text can still be preparation candidates. With `--misses-only`, only rows with `hit=false` count toward the minimum. The UTF-8 output contains each qualifying instruction once in order of earliest selected timestamp, preserving all wording and numeral forms. It carries no audio or settings.

Redacted records provide no text. The tool refuses overwrites, public checkout paths, multiline instructions, and lists exceeding the app's import limits of 300 lines and 32,768 UTF-16 code units. Inside this checkout both files must be Git-ignored under `.work`. Transfer the resulting list privately, choose **Import instruction list** in Navigation, select matching voice, engine and speed, then **Prepare exact instructions**. Review the audio while stationary. Keep the original request records for measuring repetitions and hit rates because the deduplicated list loses frequency and settings.
