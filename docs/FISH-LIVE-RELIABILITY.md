# Fish live-synthesis reliability

## What changed

The Android TTS service reads PCM and terminal events from its inference worker. If the worker exits without sending a terminal event, the service checks the completed future and reports a synthesis error. It checks the queue again before treating completion as an error so a terminal event published at the polling boundary can still be consumed. A stop request takes precedence when it arrives during the wait. Once any PCM has been offered to Android, the existing fallback policy prevents restarting the utterance with a different engine.

Debug builds can report cumulative PCM bytes produced and accepted, queue and callback phases, native graph names and run durations, and cancellation progress. The probe records first and last PCM callbacks, terminal status and stop latency. Tracing is opt-in. The app trace uses a request counter and phase names without including the prompt, reference, profile identifiers, waveform, model paths or exception messages.

## Galaxy S25 Ultra results

The device run used the existing CPU transformer. Fish used the stateful DAC except for the original-DAC control. An independent Android TTS client made all requests in airplane mode with Wi-Fi off and generated-utterance caches bypassed. The mixed sequence alternated a short navigation instruction and a longer instruction with place names, using two authorized references. Results below are client callback times. Audio onset at the speaker was outside this test.

| Request | First PCM | Total to client callback | Callback |
| --- | ---: | ---: | --- |
| Short, first pass | 8.188 s | 21.271 s | Done |
| Long, alternate voice | 2.441 s | 50.904 s | Done |
| Short, second pass | 2.394 s | 14.319 s | Done |
| Long, alternate voice again | 2.218 s | 51.218 s | Done |
| Cancel during the long prompt after first PCM | 6.626 s | 6.629 s | Stopped |
| Immediately after cancellation | 4.641 s | 14.343 s | Done |
| First request after forced app-process restart | 5.480 s | 16.156 s | Done |
| Original-DAC control after switching the decoder | 5.324 s | 17.143 s | Done |

The client received its stop callback 1 ms after requesting cancellation and had already accepted 32,768 PCM bytes. The app trace finished 330 ms after that request's first PCM, covering worker exit and service cleanup. The seven completed WAVs had valid 44.1 kHz mono PCM16 data, and the app's produced and accepted byte counts agreed for each. Five PSS samples taken at 25 s intervals during the same-process mixed sequence ranged from 2,474,252 to 2,611,913 KiB. Longer sessions require more sampling to assess memory growth. The handset's previous radio and TTS settings were restored.

The cancellation in this run exposed a race in the initial worker-exit guard. Android reported a stop correctly, while the app trace classified the worker exit as an error. The final guard checks cancellation after the queue poll and before reporting a missing terminal event. Four JVM regression tests passed on the updated build. They cover exit after partial PCM, a terminal event arriving at the polling boundary, a still-running worker, and cancellation racing worker completion. The Galaxy sequence above preceded that last guard change.

The partial-PCM timeout observed in v0.7 did not recur in this set. The cause of that incident remains unknown. The tests establish that a completed worker cannot leave the consumer waiting for an event and that expected cancellation takes precedence. An active native call or a blocked client callback would present a different trace pattern. [v0.7 device observations](archive/V0.7-FISH-ACCELERATION.md#android-system-tts-and-cancellation)

The final build also passed the airplane-mode cancellation check with both shared KV and the stateful DAC enabled. The client received 32,768 bytes before requesting stop and got `onStop` 1 ms later. The trace reported no failure and agreed on produced and accepted PCM. Two uncached requests completed during recovery, and a third completed after process restart. The 44.1 kHz WAVs were checked locally. The previous network and engine settings were restored.

## Reproduce on a prepared debug device

Use the debug APK, instrumentation APK and independent probe from the [build guide](BUILD.md). Install the Fish model and two authorized local voices. Record the current engine, decoder, transformer, airplane and Wi-Fi settings so they can be restored. For the documented baseline, choose Fish Audio, the stateful DAC and the original transformer. Put the device into airplane mode and turn Wi-Fi off.

Set `$navigationVoice` and `$alternateVoice` to two local Android voice names. The probe writes WAVs to its debug app's private `files` directory. Assign a unique output prefix for each run. Keep the results and any local profile identifiers outside Git.

```powershell
adb shell am instrument -w -r -e sampleRate 44100 -e timeout 180 -e trace true -e bypassCache true -e repetitions 2 -e outputPrefix fish-mixed -e voice $navigationVoice -e followupVoice $alternateVoice -e text '橋を渡った先を左折してください。' -e followup 'この先、試験甲通りを四百五十メートル進み、例示甲交差点で左折して、次の信号を右折してください。' dev.animetts.probe/.TtsProbe
adb shell am instrument -w -r -e sampleRate 44100 -e timeout 180 -e trace true -e bypassCache true -e outputPrefix fish-cancel -e voice $alternateVoice -e cancel true -e cancelAfterPcm true -e text '次の交差点で左折して、駅前の広場まで進んでください。' dev.animetts.probe/.TtsProbe
adb logcat -d -v threadtime -s AniTtsTrace:I
```

For recovery, issue a fresh request following the cancelled one. Force-stop the debug application and issue a new request to test process re-creation. Switch the DAC or transformer in Settings between complete requests to exercise each configuration, and restore the original settings afterward. In a long-run test, sample `adb shell dumpsys meminfo dev.animetts` on a regular interval and compare measurements within the same process.

In the trace, a busy native graph with a growing active duration and a consumer waiting for PCM indicates time inside the native call. A producer blocked at `audio-offer` with the consumer at `callback-audio` indicates callback backpressure. A completed worker with an empty event queue yields the explicit missing-terminal error. These distinctions help diagnose a future timeout without recording the words being spoken.
