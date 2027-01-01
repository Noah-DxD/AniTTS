# Set up AniTTS 1.0.1

[Back to AniTTS](../README.md) · [Android download](https://github.com/Noah-DxD/AniTTS/releases/download/v1.0.1/AniTTS-v1.0.1-arm64-v8a.apk) · [Windows download](https://github.com/Noah-DxD/AniTTS-Studio/releases/download/v0.3.0/AniTTS-Studio-Setup.exe) · [Troubleshooting](#troubleshooting-and-rollback)

## What do I need?

| What you have | What to do |
| --- | --- |
| A phone and a recording of your voice | [Install AniTTS](#install-on-your-phone), then [make a voice](#make-a-voice-on-your-phone). |
| A file ending in **.anv** | [Install AniTTS](#install-on-your-phone), then [add your voice pack](#import-and-activate-an-offline-library). |
| A voice profile ending in **.zip** | [Import the profile](#moving-from-an-earlier-version) in the Android app’s Studio mode or use it in [Windows Studio](#make-a-library-on-windows). Leave the ZIP closed. |
| A Windows PC and a phone | [Use the PC](#make-a-library-on-windows) to make the recordings, then copy one file to the phone. |
| A compatible Maps client | [Connect it](#maps-and-android-auto) after you can play a sample on the phone. |
| A car with Android Auto | Read [Android Auto installation](#android-auto-installation) before installing the modified Maps APK. |

An **APK** installs an Android app. An **EXE** runs on Windows. A **model** is a large set of files the speech engine uses to make new audio. A **voice profile** tells it whose voice to use. A **library** is a collection of finished recordings in one .anv file. Playing a library does not require the model or profile.

> Stock Google Maps cannot play these recordings. The experimental Maps client is private. Check [access and compatibility](#maps-and-android-auto) before spending time generating a pack specifically for Maps.

## Install on your phone

1. Check **Settings → About phone**. On Samsung, tap **Software information** to see your Android version. You need Android 10 or later and a 64-bit ARM device. This APK does not run on iPhone.
2. On the phone, [download AniTTS-v1.0.1-arm64-v8a.apk](https://github.com/Noah-DxD/AniTTS/releases/download/v1.0.1/AniTTS-v1.0.1-arm64-v8a.apk). If you are on the [release page](https://github.com/Noah-DxD/AniTTS/releases/tag/v1.0.1), expand **Assets** and choose the file ending in **.apk**. You can ignore both source code archives.
3. For an extra check on Windows, [compare the checksum](#check-a-download) before copying the APK to your phone.
4. Open **Files** or **My Files → Downloads**. Tap the APK. If Android asks whether this browser or file manager may install apps, allow just that source temporarily, then return to the installer. Tap **Install** and **Open**. Keep security scanning on. If Android blocks the app, stop and check the file and device policy. [Android installation help](https://support.google.com/android/answer/9457058?hl=en).
5. After installation, search Android Settings for **Install unknown apps**, select the browser or file manager you just used and turn its temporary permission back off.
6. Open **AniTTS**. Tap **Set up Navigation** if you have an .anv file. Tap **Open Studio** to make speech on the phone. **AniTTS Studio for Windows** opens a web page for the PC program.

**You should see** the voice library or Studio home. The app does not download thousands of clips or generate anything on its own. You can switch later with **Home → Switch to Navigation** or **Settings → Switch to Studio**.

## Moving from an earlier version

**From v1.0.0**, install v1.0.1 over your existing app. Your voices and settings stay in place. The previous download button still opens standalone Maps.

**From v0.9.1**, keep your old app until you have tested your new voice. The two versions have different signing identities and separate data. The internal package name of 1.0.1 is `dev.animetts.beta` to preserve compatibility with the signed release candidate. Its launcher label is **AniTTS**.

1. In the old app, open **Voices**, find your profile and choose **Export**. Save the ZIP to Downloads. Keep it private.
2. In the new app, open **Studio → Voices → Import voice profile**. Choose the ZIP. Confirm you have permission to reproduce the voice. Tap **Activate**.
3. Install your chosen model again if you want to generate speech. Settings, caches and models from v0.9.1 do not move automatically. Reimport .anv files separately in Navigation.
4. Test playback before removing anything. Removing an app clears its local data.

**Private research builds** can already own the `dev.animetts.predictive` provider. Android permits just one app to register that address. If you see a provider conflict, keep the working installation and use a separate device for 1.0.1. Do not delete a working installation to force an update.

## Make a voice on your phone

1. Record just one speaker in a quiet room. Use your own voice or get the speaker’s explicit permission. Save a clean **MP3 or WAV**. Avoid music, background voices and long stretches of silence.
2. In AniTTS, tap **Open Studio → Studio → Models and downloads**. Choose **Fish S1 Mini**, then **Download or resume**. Allow about 3.66 GB for the model plus space for the installation and recordings. Fish is for noncommercial use unless separately licensed.
3. Wait for installation to finish. Check **Settings → AI engine** and choose Fish if needed.
4. Tap **Voices → Create voice**. Enter a name such as **My voice**. Tap **Choose reference audio** and select the recording.
5. In **Exact reference transcript**, type the words you recorded. If the clip says “Hello, my name is Sam”, type those words. Do not put the sentence you want to generate here. You can leave the other settings alone.
6. Tap **Save voice**, then **Activate**. Open **Studio → Test speech**. Choose a language and type a *new* sentence, such as “Today is a sunny day.” Tap **Generate and play**. The first request may take a while.
7. Listen for clear speech. Use **Save last WAV** if you want an audio file. To hear Japanese navigation instructions, try Japanese speech before making the whole pack.

**You should hear** the new sentence. If the voice sounds wrong, check the selected profile, language and transcript. Speech quality and correctness depend on the engine and sample. The app cannot guarantee a match.

## Make a library on Android

1. [Make a voice](#make-a-voice-on-your-phone) and check the preview first. The on-phone navigation maker uses Fish.
2. Open **Studio → Make a navigation voice** and choose **Common directions** for a small first run. **Everything** uses the phone’s built-in Japanese list. The [Windows list](#make-a-library-on-windows) has more instructions.
3. Check the estimated time and space. Tap **Make** with the displayed recording count. Keep the phone powered. Use **Pause** and **Resume** if needed.
4. Tap **Play** and listen to each recording to the end. Check left and right, distances, lanes and pronunciation. Tap **Sounds right** only when correct. Otherwise choose **Discard and record again**.
5. Tap **Install** with the number of approved recordings, then **Use this voice in Navigation**. Open **Home → Play a sample**.

A pack made with Irodori on Windows plays on Android. Fish on the phone cannot extend that Irodori pack.

## Make a library on Windows

Use this route if you prefer the PC to do the generation. The phone needs only the finished .anv file. This is separate from the Studio screen inside the Android app.

### Install AniTTS Studio

1. On a Windows x64 PC, [download AniTTS-Studio-Setup.exe](https://github.com/Noah-DxD/AniTTS-Studio/releases/download/v0.3.0/AniTTS-Studio-Setup.exe) from [Studio v0.3.0](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0). This is a separate, unsigned Windows beta. [Check the file](#check-a-download). The installer downloads and verifies the numbered parts. Leave those files on GitHub.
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
6. Choose **Export approved .anv**. Save the finished file somewhere easy to find, such as your desktop. Only approved clips are exported. [Studio guide and troubleshooting](https://github.com/Noah-DxD/AniTTS-Studio#readme).

### Copy the file to the phone

1. Unlock the phone and connect it to the PC with a USB data cable.
2. Tap the USB notification on the phone and choose **File transfer**. If the phone only charges, try another cable.
3. On the PC, open **File Explorer → This PC → your phone → Internal storage → Download**. Copy your .anv file there and wait for copying to finish.
4. Disconnect the cable. Open **Files → Downloads** on the phone and check that the .anv file is there.

## Import and activate an offline library

1. Tap **Set up Navigation**. If you already finished setup, open **Voices** in Navigation mode.
2. Tap **Add from a file → Choose a file**. If you use an optional voice catalog, look under **Settings → Open advanced settings → Add from a file**.
3. Open **Downloads** and select the .anv file. Check its name, size and instruction count. A ZIP profile belongs in Studio.
4. Select **All recordings** to keep every take. Smaller editions appear when available. They keep the same instruction list with fewer takes. Tap **Install** and wait for verification.
5. Check **Home** for the active voice. If necessary, choose **Voices → Manage → Use this voice**. Tap **Play a sample**. This checks local playback independently of Maps.

**Storage.** The default library budget is 512 MiB. Change it in **Settings → Change storage limit**. Leave space for the original file, the staged import, your existing library and at least 64 MiB free. Keep a backup. Importing the same library identity replaces its recordings.

**Variety.** Open **Settings → Variety**. Simple keeps the original wording, Varied rotates up to three wordings and Rich up to five. A pack with only one wording sounds the same on all settings. Use **Play an example** when available.

## Use Android text to speech

Stay in **Studio** with a working voice and model. Choose **Home → Android TTS settings** and set **AniTTS** as the preferred engine. In the other app, select Android or system text-to-speech and choose a supported language. Test a short sentence first. For HERE WeGo, see [Japanese navigation preparation](ADVANCED.md#set-up-here-wego).

Navigation mode pauses general speech. If another app or an accessibility service depends on Android speech, select another working system engine before switching modes.

## Maps and Android Auto

**This section is optional and access is restricted.** Stock Google Maps uses its own navigation audio. Selecting AniTTS as your Android speech engine does not change it. AniTTS can still make, export and play voices without a compatible Maps client.

If you plan to use the car display, check the [Android Auto installation guide](#android-auto-installation) first.

### Connect an authorized client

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

The guide covers UnknownAuto and [Shizuku](https://github.com/RikkaApps/Shizuku). Review the permissions they request before proceeding. AniTTS itself needs neither tool. The Maps APK is still private.

1. On your phone, check that the custom voice plays in the modified Maps app.
2. With the car parked, connect the phone and open the Android Auto app launcher. Look for the modified Maps app.
3. If it appears, open it and check that you hear a familiar instruction through the car speakers. If you only see the official Maps app, use a supported navigation app.

I haven't confirmed wireless playback or verified the public 1.0.1 build in a car. See [Google’s vehicle testing guidance](https://developer.android.com/training/cars/testing) and the [roadmap](../ROADMAP.md#physical-android-auto) for details. Generated speech can be late, incorrect or absent. Follow signs, traffic laws and actual road conditions. Park safely before making changes.

## Check a download

On Windows, download the matching **SHA256SUMS.txt** from the [Android release](https://github.com/Noah-DxD/AniTTS/releases/tag/v1.0.1) or the [Windows Studio release](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0). Keep the two checksum files separate. In File Explorer, open the folder containing your download. Type **powershell** in the address bar and press Enter. Run the line for your file.

```powershell
Get-FileHash .\AniTTS-v1.0.1-arm64-v8a.apk -Algorithm SHA256
Get-FileHash .\AniTTS-Studio-Setup.exe -Algorithm SHA256
```

Compare the long value under **Hash** with the line for that filename. Uppercase and lowercase letters mean the same thing. If any characters differ, stop and download the file again from the official release.

## Troubleshooting and rollback

| What happened | What to try |
| --- | --- |
| The library is empty | No voices are bundled. Import a trusted .anv file or generate one. |
| The file is missing or rejected | Check the extension, wait for the copy to finish and try again. Import voice profile ZIPs in Studio. |
| There is not enough space | Pick a smaller edition, increase the library budget or free storage. Keep your original export. |
| The sample works but Maps is silent | Check the client, approval, Japanese voice, speed and volume. Stock Maps cannot use the pack. |
| The wrong voice plays | Check the active voice and reported playback. An unmatched request may use fallback. |
| A direction is wrong or late | Stop using the experimental voice and review the recording while parked. |
| Android speech stopped | Switch back to Studio and check the active voice, installed model and preferred Android engine. |
| Installation fails | Check Android 10+, ARM64, free space and the [upgrade notes](#moving-from-an-earlier-version). |

To go back, revoke client access, choose your previous Android speech engine and navigation app, then back up your files. **Voices → Manage → Remove voice** removes a library. Uninstalling AniTTS deletes its local data.

## Privacy and permission

Use material you have the right to use. Get explicit permission before reproducing a person’s voice. Do not impersonate people or use generated speech deceptively. Review [Android model terms](../THIRD_PARTY_NOTICES.md) and [Windows Studio terms](https://github.com/Noah-DxD/AniTTS-Studio/blob/main/THIRD_PARTY_NOTICES.md).

Local generation and playback can work offline after setup. Downloads contact external hosts. Optional catalogs use HTTPS. There is no built-in public catalog. Navigation clients may use their own network services.

Profile ZIPs can contain recordings, transcripts, images and conditioning data. Request history and reports may reveal locations. For [GitHub issues](https://github.com/Noah-DxD/AniTTS/issues), share your phone model, Android version, mode and steps with fictional examples. Keep real routes, recordings and identifying logs private. See [security reporting](../SECURITY.md).
