# AniTTS navigation roadmap

## Android 1.0.1

[Install and configure AniTTS](docs/SETUP.md) · [Windows generator](https://github.com/Noah-DxD/AniTTS-Studio) · [Library format](docs/voice-library.md)

[AniTTS 1.0.1](https://github.com/Noah-DxD/AniTTS/releases/tag/v1.0.1) links to the private [Maps 1.1.0 installer](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/tag/v1.1.0). Setup checks for MicroG RE and Coverage11. The standalone client still works with an existing services installation.

The player retrieves a prepared recording for the exact Japanese instruction. A miss leaves the decision to the compatible client. Navigation mode pauses general synthesis. Studio mode handles on-device creation and ordinary Android TTS. Live predictive speech remains deferred.

| Milestone | Evidence and scope |
| --- | --- |
| 1. Integrated playback | Local packs, indexed access and the ARM64 decoder are integrated. The separate compatible client is required for Maps playback. |
| 2. Playback reliability | Earlier stationary tests used an A54 and an unrooted S25 Ultra. A desktop Android Auto head unit demonstrated departure playback, route changes, voice switches, fallback and reconnects with research builds. |
| 3. Installation | AniTTS supports local .anv files and guided recording on the phone. The A54 isolated test imported one Windows Studio 0.3.0 export, decoded it without a model and returned a miss for an unknown cue. |
| 4. Setup and control | First launch separates Navigation from Studio. Users can review samples, adjust storage, rotate available wordings and revoke access to the voice library. |
| 5. Everyday use | In progress. The tester confirmed custom voice playback through the car speakers with the private build. Car playback on the public Android build and wireless playback remain unverified. |

### Physical Android Auto

The tester confirmed that the custom AniTTS voice played through the speakers of a 2021 Audi Q2 using factory wired Android Auto and an unrooted Galaxy S25 Ultra. This test used the private build after reinstalling the same research client. This points to installation history as a possible factor. The exact Android Auto eligibility check remains unknown.

Setup passed a clean Android 14 emulator installation and detected both installed apps on the A54. Next, check Android Auto recognition after a clean installation on a separate phone. Test fallback and reconnects separately. The earlier wireless test on an aftermarket receiver failed before the reinstall and needs a repeat.

The public app has a separate app identity. Verify client approval, playback and revocation with that identity before claiming support. Longer sessions, interruptions, battery use and recovery remain open.

## Next reliability checks

- Compare successful, missing, late, incorrect and stale instructions separately. Retain fallback when changing routes or reconnecting.
- Confirm the physical head unit and handset setup while parked. Have a passenger handle observations if further real-world validation is arranged.
- Verify profile migration, recovery from partial imports and continued access to the previous version.
- Gather feedback on installation, voice review, storage limits and pronunciation. Exclude real routes, private recordings, account details and device identifiers from reports.
- Review licensing, speaker permissions and every proposed recording before offering any public catalog.

There is no minimum library count for playback. Expand coverage based on actual gaps. Keep live prediction deferred until generation time and reliability support it.
