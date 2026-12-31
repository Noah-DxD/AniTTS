# AniTTS 0.10.0 public beta for Android

**Read this before driving.** Japanese navigation playback has been demonstrated in stationary simulations. A tester confirmed that the private build played a custom AniTTS voice through car speakers over wired Android Auto. Physical use of this beta, long journeys and interruptions such as calls have not been verified. Speech can be wrong, missing, late or left over from an earlier maneuver. Follow signs, traffic laws and actual road conditions. Never rely on generated speech alone. Park safely before changing settings, listening to samples or troubleshooting.

## Choose a starting point

| What you have | What to do |
| --- | --- |
| A trusted `.anv` library | Choose **Set up Navigation**. You can import and preview it offline without a model. |
| A Windows PC and a recording | [Generate a library on Windows](#make-a-library-on-windows), then copy it to your phone. |
| Just your phone | Choose **Open Studio** and [generate with Fish](#make-a-library-on-android). |
| An Android app that supports system text to speech | Use [Studio and Android TTS](#use-android-text-to-speech). |
| Standard Google Maps | Its built-in navigation voice cannot be replaced by installing this APK. Read [Maps and Android Auto](#maps-and-android-auto) before downloading a model. |

The beta supplies no cloned voice, public voice catalog or modified Maps APK. You do not need to generate thousands of recordings at installation. The Android app and Windows Studio are separate downloads.

## Install on your phone

1. Use Android 10 or later on a 64-bit ARM device. Get **AniTTS-v0.10.0-beta-arm64-v8a.apk** and **SHA256SUMS.txt** from the [AniTTS releases page](https://github.com/Noah-DxD/AniTTS/releases). Select the **0.10.0 beta** entry. GitHub may show an older stable release first.
2. Compare the APK’s SHA-256 with that file. Windows PowerShell users can run `Get-FileHash .\AniTTS-v0.10.0-beta-arm64-v8a.apk -Algorithm SHA256`. On Linux, run `sha256sum -c SHA256SUMS.txt` in the download folder. Stop if the values differ.
3. Open the APK in your file manager. If prompted, allow that installer source temporarily and turn the permission off afterwards. Leave Android’s security checks enabled.
4. Launch **AniTTS Beta**. Choose a mode. **Home → Switch to Navigation** unloads the model, pauses generation and disables general Android synthesis in this app. **Settings → Switch to Studio** restores the creation tools. Use **Beta guide and safety** for offline help.

### Moving from an earlier version

The public beta has its own app ID, `dev.animetts.beta`, and signing certificate. It installs alongside public v0.9.1 (`dev.animetts`). It has separate data. Keep the older app and export profiles with **Voices → Export**. In the beta, open Studio and choose **Voices → Import voice profile**. Keep the original .anv files and import those separately. Installed models, preferences and caches are not copied automatically.

**Private test builds** may already own the `dev.animetts.predictive` Android provider. Only one app can register that authority. If installation reports a provider conflict, keep the existing app and its data. Use a different test device or stay on the private build. Do not uninstall a working installation just to resolve an error.

## Import and activate an offline library

1. Copy your trusted **.anv** file to a location such as Downloads. A voice profile ZIP is a different file for Studio.
2. Open **Navigation → Voices → Add from a file → Choose a file**. On a new installation, **Set up Navigation** opens the voice list directly. If you have configured a catalog, use **Settings → Open advanced settings → Add from a file**.
3. Select the file. Check its name, size and instruction count. Choose **All recordings** to keep every available take. Smaller editions appear when the library contains enough alternatives. They keep the same set of instructions with fewer recordings per instruction.
4. Tap **Install** and wait for verification. The first usable voice is usually selected automatically. Choose **Voices → Manage → Use this voice** to switch if needed.
5. On **Home**, check the active name and play a sample. A working preview verifies local playback. Check the Maps connection separately.

### Storage and variety

**Settings → Change storage limit** adjusts the budget for installed libraries. The initial budget is 512 MiB. Install size depends on the voice, audio compression and number of takes. Keep free space for the staged import, your existing library and at least 64 MiB in reserve. The source file in Downloads also occupies space. Reimport the original file to change the size of a manually installed voice. Installing another pack with the same identity replaces its recordings.

**Settings → Variety** controls which available wordings can rotate. Simple keeps the original wording, Varied allows up to three, and Rich allows up to five. A pack with one wording sounds the same across these settings. This does not generate new speech. Use **Play an example** when available. Check distances, lane choices, turn direction and pronunciation.

## Make a library on Windows

1. Get [AniTTS Studio for Windows x64](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0). Download **AniTTS-Studio-Setup.exe**. It handles the numbered parts. Select Irodori on CPU or supported NVIDIA hardware, or Fish on CPU for noncommercial use. AMD and Intel systems can use CPU generation.
2. Choose **New voice pack**. Import an Android profile ZIP, or choose **Use an audio sample** and enter its exact transcript. Use a clean single-speaker recording that you have permission to reproduce.
3. Start with **Benchmark & preview**. Choose Essential, Standard, Complete or Custom for the actual project. The complete Japanese list currently has 4,788 instructions. Rich can add alternative wordings for common directions. Coverage depends on exact requests.
4. Generate and listen to each recording. Reject mistakes and retry. Automatic speech recognition can miss wrong directions, pronunciations or numbers. Choose **Export approved .anv**. Copy the file to your phone and [import it](#import-and-activate-an-offline-library). Windows model files stay on the PC.

## Make a library on Android

1. Open Studio. In **Studio → Models and downloads**, select **Fish S1 Mini** and choose **Download or resume**. Allow about 3.66 GB for the model plus space for staging and recordings. Select Fish under **Settings → AI engine** if necessary.
2. Under **Voices**, create or import a voice profile. Use your own voice or get the speaker’s explicit permission. Enter the exact words in the MP3 or WAV, save, then activate the profile. Check **Studio → Test speech** first.
3. Choose **Studio → Make a navigation voice**. Start with **Common directions**. **Everything** uses the phone’s built-in list, which is smaller than the Windows list. Check the estimate before starting. Keep the phone powered and pause if needed.
4. Listen to the end of each recording. Choose **Sounds right** or **Discard and record again**. Install approved clips and choose **Use this voice in Navigation**. Phone generation uses Fish. A Windows Irodori pack can be played on Android but cannot be extended by Fish.

## Maps and Android Auto

**Standard Google Maps does not consume AniTTS libraries.** Selecting AniTTS as the default Android TTS engine does not change this. The research setup used a separate compatible client based on Maps 26.44 with an AniTTS playback adapter. This release does not provide that client, Google software, a patch installer or support for arbitrary Maps versions. If you do not already have a compatible client, you can still create libraries, preview them and use system TTS.

If the expected package is missing, **Home → Maps integration → Download Maps client** accepts an HTTPS link from your client provider. No public client download is configured. Review the destination and verify the publisher before installing. Return to Home after installation. Detection alone does not confirm that the client supports AniTTS or Android Auto. You can skip this step for local playback.

For an existing, trusted client with the adapter installed on the same phone and Android profile:

1. Set the client’s app language and navigation voice to Japanese. Use normal speed (100%), enable spoken directions and check the client’s own fallback voice first. Keep its fallback available.
2. Activate a library in AniTTS **Navigation** mode. Open **Home → Maps integration**. If the expected package is present, **Allow Maps access** shows its package and the start of its signing certificate fingerprint. Verify the client’s origin before allowing access. Package detection alone does not prove compatibility. A changed signing key requires fresh approval.
3. While parked, use the client’s preview or a supported simulated route. Check **Home** for reported playback. A matching request returns a stored clip. An unavailable or unrecognized instruction is left to the client’s fallback. Some voices can alternate within a route. Nothing is synthesized on demand by this bridge.
4. For Android Auto, connect your phone using your normal supported setup. If the compatible app is available on the head unit, select it explicitly instead of the stock Maps app. Check navigation audio, mute state and guidance volume while stationary. Android Auto can remember a previously selected navigation app. If the client does not appear, use normal supported navigation. Do not change settings while moving.
5. To stop sharing, choose **Home → Revoke Maps access**. Switching to Studio also disables external playback while that mode is active. Revoking access clears the saved grant.

Earlier Galaxy A54 and unrooted Galaxy S25 Ultra tests used simulated routes and a desktop head unit. Those results do not establish compatibility with a specific car or the new beta package identity. The public beta’s separate A54 check covered one Studio export, local decoding, an exact match and a missing instruction.

## Use Android text to speech

Stay in Studio and create a working voice and model. Open **Home → Android TTS settings** and choose **AniTTS Beta** as your preferred engine. In a supporting client, select system TTS and a matching language. Use the client’s stationary preview. For HERE WeGo, see the [Japanese preparation guide](../README.md#set-up-here-wego). Before switching to Navigation mode, restore another system engine if other apps or accessibility services rely on TTS.

## Troubleshooting and rollback

| Symptom | Action |
| --- | --- |
| Voice file rejected | Check that the file is a complete .anv export. Copy it again. Keep ZIP profiles in Studio. |
| Over limit or out of space | Raise the library budget, choose a smaller edition or free storage. Keep a backup before replacing anything. |
| Sample plays, Maps does not | Check the active client, its Japanese voice, speed, approval and audio output. A route may have no exact matches. |
| Late, wrong or missing audio | Stop using the experimental voice, restore standard guidance and review the pack while parked. |
| No general speech | Switch back to Studio, activate a voice and check the installed model and Android TTS settings. |
| App cannot install | Confirm ARM64, Android 10+, available storage and package identity. A private test build can cause a provider conflict. |

To roll back, revoke client access, choose your previous Android TTS engine and navigation app, and keep copies of your .anv files and profile exports. Removing **AniTTS Beta** clears its local data. The separate public v0.9.1 installation keeps its data. **Voices → Manage → Remove voice** removes a library without uninstalling the app.

## Permission, privacy and limitations

Only use material you have the right to use. Obtain explicit consent before reproducing another person’s voice. Do not impersonate people or use generated speech deceptively. The engine and reference audio affect accuracy and quality. The app cannot guarantee a correct reading. Fish S1 Mini is offered for noncommercial use under CC BY-NC-SA 4.0 unless separately licensed. Review [third-party and model terms](../THIRD_PARTY_NOTICES.md).

Local generation and playback work offline after setup. Explicit downloads contact external hosts. Optional voice catalogs use HTTPS. There is no built-in public catalog. A connected client can request matching recordings, so grant access only to a trusted app. Do not assume the navigation client itself operates offline.

Profiles can contain recordings, transcripts, images and conditioning data. Optional request history, diagnostics and exported files may reveal private information. Keep these out of public reports. Report the phone model, Android version, mode and steps with fictional examples through [GitHub issues](https://github.com/Noah-DxD/AniTTS/issues). Use the [security policy](../SECURITY.md) for private security reports.
