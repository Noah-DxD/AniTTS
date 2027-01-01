# AniTTS

**Custom Japanese navigation voices for Google Maps and Android Auto.** Start with a short recording of a voice you like. AniTTS turns it into a voice pack for turns, lane changes, motorway exits and arrival announcements.

**[Download AniTTS](https://github.com/Noah-DxD/AniTTS/releases/download/v1.0.1/AniTTS-v1.0.1-arm64-v8a.apk)** · **[Download Maps + microG](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/download/v1.1.0/CustomTTS-Gmaps-Setup.apk)** · [Installation](#installation) · [Google Maps setup](#google-maps-setup) · [Full guide](docs/SETUP.md) · [AniTTS Studio for Windows](https://github.com/Noah-DxD/AniTTS-Studio) · [Releases](https://github.com/Noah-DxD/AniTTS/releases)

Install **AniTTS** to create and play voice packs. For directions, [CustomTTS Setup](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/download/v1.1.0/CustomTTS-Gmaps-Setup.apk) installs the Maps client and microG on the same phone. Stock Google Maps uses its own voice.

## Why I built it

I wanted Google Maps to give me directions in Japanese in a voice I picked myself. Getting my phone to say “turn left” was the easy part. Getting it to say it *before* I passed the turn was a bit harder.

After hearing the same directions over and over, I figured I could just make the recordings ahead of time. That also meant I could listen to every line and fix the ones that sounded off before I got in the car.

## Google Maps and Android Auto

Say you're about 300 metres from a left turn. When the Maps client asks for **およそ300メートル先、左方向です** (“In about 300 metres, turn left”), AniTTS looks up the recording on your phone and plays it. If that instruction is missing, Maps can use its usual voice.

With **Rich** selected, common directions can have up to five different wordings. That way you hear the same voice without the exact same line at every turn. Playback works offline and the phone doesn't need to load a speech model. Maps may still need a connection.

I got my custom voice playing through the speakers of a **2021 Audi Q2** using a Galaxy S25 Ultra, wired Android Auto and a private build. I haven't verified wireless playback or tested the public 1.0.1 build in a car yet.

## Make your own navigation voice

1. **Pick a voice.** Use a short MP3 or WAV of one speaker and type exactly what they said. Only use a voice you have permission to reproduce.
2. **Choose the directions.** Make a pack on [Android](docs/SETUP.md#make-a-library-on-android) or use [AniTTS Studio on Windows](https://github.com/Noah-DxD/AniTTS-Studio#installation). Studio lets you start with 250 instructions or choose from 4,788.
3. **Listen and edit.** Check the distances, lanes and turns. Redo any lines that sound wrong. Export the approved recordings as one `.anv` file if you're using a PC.
4. **Try it on your phone.** Open Navigation in AniTTS, activate the pack and tap **Play a sample**. Follow the [Google Maps setup](#google-maps-setup) to hear it on a route.

## AniTTS Studio

You can make a voice pack on your phone, but generating a few thousand recordings takes a while. That's why I made [AniTTS Studio](https://github.com/Noah-DxD/AniTTS-Studio) for Windows.

Studio can generate a pack on the CPU or use an NVIDIA GPU with Irodori. Once you've reviewed the recordings, you only need to copy one `.anv` file to your phone. The models stay on the PC.

[Download Studio for Windows](https://github.com/Noah-DxD/AniTTS-Studio/releases/download/v0.3.0/AniTTS-Studio-Setup.exe) · [Make your first voice pack](docs/SETUP.md#make-a-library-on-windows)

## Android text-to-speech

You can also use AniTTS as your Android speech engine or save individual lines as WAV files. Fish Audio supports Japanese, English and Dutch. Pocket TTS and Qwen are also available for Japanese. The navigation packs are currently Japanese only.

## Installation

**Using Android Auto?** Install AniTTS on your phone as usual. Read [Android Auto installation](#android-auto-installation) before installing the modified Maps APK.

You'll need an **ARM64 phone running Android 10 or later**. The download is about 90 MiB. If you already have a voice pack, you can skip the model download entirely.

**Already on v1.0.0?** Install v1.0.1 over it to get the new download button. Keep your current voice packs and working Maps installation.

**Upgrading from v0.9.1?** Keep the old app until you've moved your voices. Version 1.0 installs separately. If you're running a private build, read the [upgrade notes](docs/SETUP.md#moving-from-an-earlier-version) first.

1. Check your Android version under **Settings → About phone**. On Samsung, tap **Software information**.
2. On the phone, [download AniTTS-v1.0.1-arm64-v8a.apk](https://github.com/Noah-DxD/AniTTS/releases/download/v1.0.1/AniTTS-v1.0.1-arm64-v8a.apk). If you are on the [release page](https://github.com/Noah-DxD/AniTTS/releases/tag/v1.0.1), expand **Assets** and choose the file ending in **.apk**. You can ignore both source code archives.
3. For an extra check on Windows, [compare the checksum](docs/SETUP.md#check-a-download) before copying the APK to your phone.
4. Open **Files** or **My Files → Downloads**. Tap the APK. If Android asks whether this browser or file manager may install apps, allow just that source temporarily, then return to the installer. Tap **Install** and **Open**. Keep security scanning on. If Android blocks the app, stop and check the file and device policy. [Android installation help](https://support.google.com/android/answer/9457058?hl=en).
5. After installation, search Android Settings for **Install unknown apps**, select the browser or file manager you just used and turn its temporary permission back off.
6. Open **AniTTS**. Tap **Set up Navigation** if you have an .anv file. Tap **Open Studio** to make speech on the phone. **AniTTS Studio for Windows** opens a web page for the PC program.

**You should see** the voice library or Studio home. The app does not download thousands of clips or generate anything on its own. You can switch later with **Home → Switch to Navigation** or **Settings → Switch to Studio**.

### Finish your setup

Open the section that matches what you have.

- **A recording of your voice** — start with **Create a voice and hear it speak**.
- **A voice profile (`.zip`)** — follow **Move my profiles from an earlier version**. Leave the ZIP closed.
- **A finished voice pack (`.anv`)** — go straight to **Install a voice pack and play a sample**.
- **A PC and a phone** — choose **Make a navigation pack on Windows and copy it to my phone**.

<details>
<summary><strong>Move my profiles from an earlier version</strong></summary>

**From v0.9.1**, keep your old app until you have tested your new voice. The two versions have different signing identities and separate data. The internal package name of 1.0.1 is `dev.animetts.beta` to preserve compatibility with the signed release candidate. Its launcher label is **AniTTS**.

1. In the old app, open **Voices**, find your profile and choose **Export**. Save the ZIP to Downloads. Keep it private.
2. In the new app, open **Studio → Voices → Import voice profile**. Choose the ZIP. Confirm you have permission to reproduce the voice. Tap **Activate**.
3. Install your chosen model again if you want to generate speech. Settings, caches and models from v0.9.1 do not move automatically. Reimport .anv files separately in Navigation.
4. Test playback before removing anything. Removing an app clears its local data.

**Private research builds** can already own the `dev.animetts.predictive` provider. Android permits just one app to register that address. If you see a provider conflict, keep the working installation and use a separate device for 1.0.1. Do not delete a working installation to force an update.

</details>

<details>
<summary><strong>Create a voice and hear it speak</strong></summary>

1. Record just one speaker in a quiet room. Use your own voice or get the speaker’s explicit permission. Save a clean **MP3 or WAV**. Avoid music, background voices and long stretches of silence.
2. In AniTTS, tap **Open Studio → Studio → Models and downloads**. Choose **Fish S1 Mini**, then **Download or resume**. Allow about 3.66 GB for the model plus space for the installation and recordings. Fish is for noncommercial use unless separately licensed.
3. Wait for installation to finish. Check **Settings → AI engine** and choose Fish if needed.
4. Tap **Voices → Create voice**. Enter a name such as **My voice**. Tap **Choose reference audio** and select the recording.
5. In **Exact reference transcript**, type the words you recorded. If the clip says “Hello, my name is Sam”, type those words. Do not put the sentence you want to generate here. You can leave the other settings alone.
6. Tap **Save voice**, then **Activate**. Open **Studio → Test speech**. Choose a language and type a *new* sentence, such as “Today is a sunny day.” Tap **Generate and play**. The first request may take a while.
7. Listen for clear speech. Use **Save last WAV** if you want an audio file. To hear Japanese navigation instructions, try Japanese speech before making the whole pack.

**You should hear** the new sentence. If the voice sounds wrong, check the selected profile, language and transcript. Speech quality and correctness depend on the engine and sample. The app cannot guarantee a match.

</details>

<details>
<summary><strong>Use AniTTS as my Android speech engine</strong></summary>

Stay in **Studio** with a working voice and model. Choose **Home → Android TTS settings** and set **AniTTS** as the preferred engine. In the other app, select Android or system text-to-speech and choose a supported language. Test a short sentence first. For HERE WeGo, see [Japanese navigation preparation](docs/ADVANCED.md#set-up-here-wego).

Navigation mode pauses general speech. If another app or an accessibility service depends on Android speech, select another working system engine before switching modes.

</details>

<details>
<summary><strong>Make a navigation pack on my phone</strong></summary>

1. [Make a voice](docs/SETUP.md#make-a-voice-on-your-phone) and check the preview first. The on-phone navigation maker uses Fish.
2. Open **Studio → Make a navigation voice** and choose **Common directions** for a small first run. **Everything** uses the phone’s built-in Japanese list. The [Windows list](docs/SETUP.md#make-a-library-on-windows) has more instructions.
3. Check the estimated time and space. Tap **Make** with the displayed recording count. Keep the phone powered. Use **Pause** and **Resume** if needed.
4. Tap **Play** and listen to each recording to the end. Check left and right, distances, lanes and pronunciation. Tap **Sounds right** only when correct. Otherwise choose **Discard and record again**.
5. Tap **Install** with the number of approved recordings, then **Use this voice in Navigation**. Open **Home → Play a sample**.

A pack made with Irodori on Windows plays on Android. Fish on the phone cannot extend that Irodori pack.

</details>

<details>
<summary><strong>Make a navigation pack on Windows and copy it to my phone</strong></summary>

Use this route if you prefer the PC to do the generation. The phone needs only the finished .anv file. This is separate from the Studio screen inside the Android app.

### Install AniTTS Studio

1. On a Windows x64 PC, [download AniTTS-Studio-Setup.exe](https://github.com/Noah-DxD/AniTTS-Studio/releases/download/v0.3.0/AniTTS-Studio-Setup.exe) from [Studio v0.3.0](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0). This is a separate, unsigned Windows beta. [Check the file](docs/SETUP.md#check-a-download). The installer downloads and verifies the numbered parts. Leave those files on GitHub.
2. Open **Downloads** and double-click the installer. Read the model terms, choose an engine and select a new folder. Connect to the internet for setup. You do not need to install Python or a CUDA toolkit separately.
3. With an NVIDIA card that has about 8 GB of graphics memory and a current driver, try **Irodori → NVIDIA CUDA**. With AMD, Intel or no dedicated graphics card, choose **CPU**. Both engines have a CPU option. Allow the following free space during setup, plus space for your projects.

| Selection | Free space | Notes |
| --- | ---: | --- |
| Irodori v5 Small | 23 GB | CPU or compatible NVIDIA GPU. Preserve its watermark. |
| Fish S1 Mini | 11 GB | CPU. Noncommercial use unless separately licensed. |
| Both | 31 GB | Compare engines before committing to a large job. |

### Generate and review

1. Open **AniTTS Studio → New voice pack**. Choose an exported voice profile ZIP, or choose **Use an audio sample** and enter its exact spoken words. Confirm permission.
2. Select your engine and processor. Try **Benchmark & preview**. This creates four Japanese samples in a separate project. Listen and check the time estimate.
3. For the actual library, choose **Essential** (250 instructions), **Standard** (2,000), **Complete** (4,788) or **Custom**. Start small. To use your own list, choose **TXT template**, keep one instruction per line and save as UTF-8. Spacing and punctuation affect matching. Unknown instructions might never play.
4. Choose **Simple**, **Varied** or **Rich**. Rich can provide up to five wordings for each of the first 192 common instructions. Complete with Rich plans up to 5,556 recordings. An instruction is the request, and the recordings are the different ways to say it.
5. Start generation. If you pause, reopen the job under **Projects**. Listen to the compressed clips and approve only correct ones. Retry mistakes. Automatic checks can miss wrong directions and numbers.
6. Choose **Export approved .anv**. Save the finished file somewhere easy to find, such as your desktop. Only approved clips are exported. [Studio guide and troubleshooting](https://github.com/Noah-DxD/AniTTS-Studio#create-your-first-voice-pack).

### Copy the file to the phone

1. Unlock the phone and connect it to the PC with a USB data cable.
2. Tap the USB notification on the phone and choose **File transfer**. If the phone only charges, try another cable.
3. On the PC, open **File Explorer → This PC → your phone → Internal storage → Download**. Copy your .anv file there and wait for copying to finish.
4. Disconnect the cable. Open **Files → Downloads** on the phone and check that the .anv file is there.

</details>

<details>
<summary><strong>Install a voice pack and play a sample</strong></summary>

1. Tap **Set up Navigation**. If you already finished setup, open **Voices** in Navigation mode.
2. Tap **Add from a file → Choose a file**. If you use an optional voice catalog, look under **Settings → Open advanced settings → Add from a file**.
3. Open **Downloads** and select the .anv file. Check its name, size and instruction count. A ZIP profile belongs in Studio.
4. Select **All recordings** to keep every take. Smaller editions appear when available. They keep the same instruction list with fewer takes. Tap **Install** and wait for verification.
5. Check **Home** for the active voice. If necessary, choose **Voices → Manage → Use this voice**. Tap **Play a sample**. This checks local playback independently of Maps.

**Storage.** The default library budget is 512 MiB. Change it in **Settings → Change storage limit**. Leave space for the original file, the staged import, your existing library and at least 64 MiB free. Keep a backup. Importing the same library identity replaces its recordings.

**Variety.** Open **Settings → Variety**. Simple keeps the original wording, Varied rotates up to three wordings and Rich up to five. A pack with only one wording sounds the same on all settings. Use **Play an example** when available.

</details>

## Google Maps setup

You'll need a working voice pack and [CustomTTS Gmaps](https://github.com/Noah-DxD/CustomTTS-Gmaps#installation). If you only want to make or preview a voice, you're done once the sample plays.

If you plan to use the car display, check the [Android Auto installation guide](#android-auto-installation) first.

### Connect AniTTS to Maps

**Choose one download.** [CustomTTS Setup](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/download/v1.1.0/CustomTTS-Gmaps-Setup.apk) includes Maps and MicroG RE 7.3.0. The [standalone Maps APK](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/download/v1.1.0/CustomTTS-Gmaps-Coverage11.apk) is for phones that already have compatible services. If both apps work, keep them.

1. In Navigation, tap **Home → Play a sample** and check that you hear the right voice.
2. Open **Home → Maps integration**. If the client is missing, tap **Download Maps + microG**. If Maps and microG are already installed, skip to step 5. If only microG is missing, use the [Setup link](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/download/v1.1.0/CustomTTS-Gmaps-Setup.apk) directly.
3. Save [SHA256SUMS.txt](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/download/v1.1.0/SHA256SUMS.txt) and [verify your download](https://github.com/Noah-DxD/CustomTTS-Gmaps#2-install-coverage11). Open **Files → Downloads**, tap the APK and choose **Install**. Use the same Android profile as AniTTS.
4. Open **CustomTTS Setup**. Follow the prompts to install **MicroG RE** and **CustomTTS Gmaps**. Android asks for confirmation for each missing app. When both cards are checked, you can remove Setup and keep both apps. If you chose standalone Maps, skip the wizard. Return to AniTTS **Home**.
5. Verify the client’s source, package `app.morphe.android.apps.maps` and signing fingerprint with its provider. If you trust it, tap **Allow Maps access** and confirm. This lets that client request matching recordings. Package detection alone does not establish compatibility. A changed signing key requires fresh approval.
6. In the compatible client, set the app language and guidance voice to Japanese. Choose normal speed (100%), unmute directions and check its fallback voice. While parked, use a preview or a supported simulated route. Look for reported playback on AniTTS Home. A missing recording leaves playback to the client, so the voice can change.
7. To stop sharing, choose **Home → Revoke Maps access**. Switching to Studio also pauses client playback.

### Android Auto installation

AniTTS runs on your phone. The app you're looking for on the car screen is **CustomTTS Gmaps**. You don't install an APK on the car itself.

When I installed the modified Maps APK with the normal Android installer, it worked on my phone but **only the official Maps app appeared in Android Auto**. I used **UnknownAuto** for the Maps APK in the setup that worked over USB in my 2021 Audi Q2.

**[Installation guide](https://github.com/GitMag/UnknownAuto#install-unknownauto)** · UnknownAuto on GitHub

The guide covers UnknownAuto and [Shizuku](https://github.com/RikkaApps/Shizuku). Review the permissions they request before proceeding. AniTTS itself needs neither tool.

1. On your phone, check that the custom voice plays in the modified Maps app.
2. With the car parked, connect the phone and open the Android Auto app launcher. Look for the modified Maps app.
3. If it appears, open it and check that you hear a familiar instruction through the car speakers. If you only see the official Maps app, use a supported navigation app.

I haven't confirmed wireless playback or verified the public 1.0.1 build in a car. See [Google’s vehicle testing guidance](https://developer.android.com/training/cars/testing) and the [roadmap](ROADMAP.md#physical-android-auto) for details. Generated speech can be late, incorrect or absent. Follow signs, traffic laws and actual road conditions. Park safely before making changes.

## Installation help

<details>
<summary><strong>Verify an APK or Windows installer</strong></summary>

On Windows, download the matching **SHA256SUMS.txt** from the [Android release](https://github.com/Noah-DxD/AniTTS/releases/tag/v1.0.1) or the [Windows Studio release](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0). Keep the two checksum files separate. In File Explorer, open the folder containing your download. Type **powershell** in the address bar and press Enter. Run the line for your file.

```powershell
Get-FileHash .\AniTTS-v1.0.1-arm64-v8a.apk -Algorithm SHA256
Get-FileHash .\AniTTS-Studio-Setup.exe -Algorithm SHA256
```

Compare the long value under **Hash** with the line for that filename. Uppercase and lowercase letters mean the same thing. If any characters differ, stop and download the file again from the official release.

</details>

<details>
<summary><strong>Troubleshoot installation or go back to my previous setup</strong></summary>

| What happened | What to try |
| --- | --- |
| The library is empty | No voices are bundled. Import a trusted .anv file or generate one. |
| The file is missing or rejected | Check the extension, wait for the copy to finish and try again. Import voice profile ZIPs in Studio. |
| There is not enough space | Pick a smaller edition, increase the library budget or free storage. Keep your original export. |
| The sample works but Maps is silent | Check the client, approval, Japanese voice, speed and volume. Stock Maps cannot use the pack. |
| The wrong voice plays | Check the active voice and reported playback. An unmatched request may use fallback. |
| A direction is wrong or late | Stop using the experimental voice and review the recording while parked. |
| Android speech stopped | Switch back to Studio and check the active voice, installed model and preferred Android engine. |
| Installation fails | Check Android 10+, ARM64, free space and the [upgrade notes](docs/SETUP.md#moving-from-an-earlier-version). |

To go back, revoke client access, choose your previous Android speech engine and navigation app, then back up your files. **Voices → Manage → Remove voice** removes a library. Uninstalling AniTTS deletes its local data.

</details>

## Privacy

After setup, you can generate speech and play recordings offline. Model downloads and optional catalogs use the internet. Navigation apps may use their own network services.

Voice profiles can include your recording and transcript. Logs can reveal your route. If you [report a problem](https://github.com/Noah-DxD/AniTTS/issues), include your phone model, Android version and the steps to reproduce it with a made-up example. Keep your recordings and real routes private.

## Development

[Documentation](docs/README.md) · [Build from source](docs/BUILD.md) · [Engines and benchmarks](docs/ADVANCED.md) · [Voice pack format](docs/voice-library.md) · [Roadmap](ROADMAP.md) · [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

## Special thanks

- **Maps integration** · [FangKampanat’s gmaps-patches](https://github.com/fangkampanat/gmaps-patches), [Morphe](https://github.com/MorpheApp/morphe-patches), [bearinmindcat](https://github.com/bearinmindcat/morphe-patches) and [JohninNL’s Dutch App Patches](https://codeberg.org/JohninNL/nl-morphe-patches)
- **Google services compatibility** · [microG](https://github.com/microg/GmsCore), [ReVanced GmsCore](https://github.com/ReVanced/GmsCore) and [Morphe microG, formerly MicroG-RE](https://github.com/MorpheApp/morphe-microg)
- **Android Auto testing** · [GitMag’s UnknownAuto](https://github.com/GitMag/UnknownAuto) and [Shizuku](https://github.com/RikkaApps/Shizuku)
- **Voices and models** · [Fish Audio](https://github.com/fishaudio/fish-speech), [crobs808](https://huggingface.co/crobs808/voicex-s1mini-onnx), [Aratako’s Irodori](https://huggingface.co/Aratako/Irodori-TTS-v5-Small), [Kyutai](https://github.com/kyutai-labs/pocket-tts), takuma104, BricksDisplay and [Qwen](https://github.com/QwenLM/Qwen3-TTS)
- **Speech generation and playback** · [ONNX Runtime](https://github.com/microsoft/onnxruntime), [codec.cpp](https://github.com/mybigday/codec.cpp), [llama.cpp](https://github.com/ggml-org/llama.cpp), [ggml](https://github.com/ggml-org/ggml), [Opus](https://github.com/xiph/opus) and the Kotlin contributors

## License

The original AniTTS code uses [Apache 2.0](LICENSE). The [third-party notices](THIRD_PARTY_NOTICES.md) cover the libraries, model packs and bundled Fish graph templates. Fish S1 Mini and its adapted graphs use [CC BY-NC-SA 4.0](app/src/main/assets/licenses/Model-CC-BY-NC-SA-4.0.txt). AniTTS is independent of Google and the projects listed above.
