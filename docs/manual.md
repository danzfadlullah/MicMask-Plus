# MicMask User Manual
<!-- manual-rev: 2026122201 -->

> This manual is written for MicMask 2.1.3 (stable release). The manual is updated with the project; in the app, "Settings → Other → Tutorials" automatically fetches the latest version.

## Table of Contents

1. [Three Steps to Get Started](#three-steps-to-get-started)
2. [Which One Should I Choose](#which-one-should-i-choose)
3. [Introduction](#introduction)
4. [System Requirements](#system-requirements)
5. [Installation and Updates](#installation-and-updates)
6. [Run Modes](#runtime-mode) (How audio is routed to other apps)
7. [Three Voice-Changing Methods](#three-voice-changing-methods)
8. [First-Time Setup](#first-time-setup-flow)
9. [AI Real-Time Voice Changer](#real-time-ai-voice)
10. [Importing Voices](#importing-voices)
11. [Basic Voice Changing and Virtual Sound Card](#basic-voice-change-and-sound-card)
12. [Floating Window](#floating-window)
13. [File Voice Changer, Text-to-Speech, and Sound Effect Packs](#file-voice-change-text-to-speech-and-sound-packs)
14. [Sharing and Open With](#sharing-and-open-with)
15. [Sound Transfer](#transmit) (Send audio between your phone and a computer / another phone)
16. [Using in QQ / WeChat / Games](#using-in-qq--wechat--games)
17. [Reading the Performance Status Line](#how-to-read-the-performance-status-line)
18. [FAQ and Troubleshooting](#faq-and-troubleshooting)
19. [Exporting Logs and Feedback](#exporting-logs-and-reporting)
20. [Donation Support](#support-and-donations)
21. [Disclaimer and Model Licensing](#disclaimer-and-model-licensing)
22. [Open Source License](#open-source-license)

---

## Three Steps to Get Started

If it is your first time, just follow these three steps; you can read the details later.

1. **Install**: Download `MicMask-<version>-android-arm64-v8a.apk` from [GitHub Releases](https://github.com/danzfadlullah/MicMask-Plus/releases/latest) and install it. Then install [Shizuku](https://shizuku.rikka.app/) and start it following its prompts (if your phone is already rooted, you can skip it; see [Run Modes](#runtime-mode)). Open MicMask, go to **Settings → Run Mode** and select "Shizuku Mode" (or "ROOT Mode"), then tap Allow in the authorization dialog that appears.
2. **Prepare a voice (model)**: MicMask does not include any voices. In **Settings → Model repository**, add a repository you trust, then go back to the bottom bar **Voice Changer → AI Voice** and download a voice from "Model repository"; if you already have a model file, tap "Import model" or share the file to "Import to MicMask" (if online download is unavailable, you can download base models and voices from the official [Resources page](https://micmask.taocrypt.com/resources/) via cloud storage). After downloading / importing, tap it to select it.
3. **Tap Start**: In **Voice Changer → AI Voice**, tap "Start" on the top card, then switch to WeChat, QQ, or a game and speak normally; the other party will hear the changed voice. Want to hear the effect first: press and hold "Hold to Record Preview", say a sentence, and release to play it back.

> For first-time use, it is recommended to run "Performance test" once (above the local voice list) so the app can automatically tune parameters for your phone. Latency reference: measured about 300 ms on Snapdragon 8 Gen 3 at the standard preset.

---

## Which One Should I Choose

First decide where you want to change your voice, then configure the combination in the table. "Run Mode" determines how audio is routed to other apps, "Voice-changing method" determines what your voice sounds like, and "Sound Transfer" is used to work with a computer or another phone.

| What you want to do | Run Mode | Voice-changing method / Sound Transfer | Also needed |
| --- | --- | --- | --- |
| WeChat / QQ voice calls, voice messages | Shizuku or ROOT Mode | AI Voice (use Basic Voice to save battery) | Speaker playback easily causes echo; headphones recommended |
| In-game mic in Honor of Kings and other games | Shizuku or ROOT Mode | AI Voice | Headphones recommended; if performance is insufficient, see the last two rows |
| Douyin live streaming, video recording, other recording apps | Shizuku or ROOT Mode | AI Voice / Basic Voice; use Virtual Sound Card for singing | — |
| Recording changed voice with the system recorder | Shizuku or ROOT Mode | AI Voice | Does not work on some vivo / iQOO phones; use the next row instead |
| vivo / iQOO system recorder, apps where the system mutes the phone mic | Phone: Shizuku / ROOT | Sound Transfer: voice-changing software on a computer (RVC, etc.) changes the voice, MicMask Desktop sends it to the phone, and the phone only turns on "Receive" ([Usage 5](#8-setups-two-devices--which-one-has-the-microphone)) | Install MicMask Desktop and voice-changing software on the computer; same network or remote connection |
| Phone too slow, want another phone to do the processing | This phone: Shizuku / ROOT / System Permission Mode | On the other phone, enable "Voice change for the other party" in Advanced; on this phone, turn on "Receive" + "Send" and connect to it ([Usage 2](#8-setups-two-devices--which-one-has-the-microphone)) | The other phone can run AI Voice; both on the same network or using a remote connection |
| Phone too slow, want a computer to change the voice | Phone: Shizuku / ROOT | Phone turns on "Send" + "Receive" to connect to the computer; voice-changing software on the computer processes it and sends it back ([Usage 6](#8-setups-two-devices--which-one-has-the-microphone)) | Install MicMask Desktop and voice-changing software such as RVC on the computer |
| Use the phone as a voice-changing mic for a computer | Any | Phone voice changing + "Send", computer turns on Receive ([Usage 3](#8-setups-two-devices--which-one-has-the-microphone)) | Install MicMask Desktop (VB-CABLE also required) or MicYou desktop on the computer |
| No Shizuku and no ROOT | Normal Mode | Record a sentence, play a sentence (speaker) | The other party will also hear your original voice; limited effect |
| ROOT phone whose shell lacks audio permission (e.g. some Android 11 Xiaomi phones) | System Permission Mode (flash MicMask module) | AI / Basic Voice | Magisk / KernelSU / APatch |

---

## Introduction

MicMask is a **native real-time AI voice-changing app for Android**. It converts your voice into another voice in real time locally on the phone and routes it directly into the microphone of apps such as QQ, WeChat, and games, so the other party hears the changed voice.

Key features:

- **No Root required**: Uses [Shizuku](https://shizuku.rikka.app/) to route audio directly into the microphones of other apps; rooted phones can also skip Shizuku (ROOT Mode, system permission module).
- **No virtual machine or dual-app container**: Just install and open the target app normally.
- **True local AI inference**: Based on RVC voice conversion, ONNX Runtime runs on the phone's CPU; recordings are not uploaded to any server.
- **Latency**: Measured about 300 ms on Snapdragon 8 Gen 3 at the standard preset.
- **Free and open source**: GPL-3.0 license, source code publicly available on GitHub.

In addition to AI real-time voice changing, MicMask also offers Basic Voice (pitch shift + voice effects), Virtual Sound Card, sound effect pack mic injection, file voice changing, text-to-speech, and "Sound Transfer" (send audio between your phone and a computer / another phone).

---

## System Requirements

| Item | Requirement |
| --- | --- |
| Android version | Installation requires Android 8.0 or later; **Shizuku injection mode requires Android 10 or later** |
| Processor architecture | Only supports **arm64-v8a** (64-bit ARM); does not support 32-bit phones or x86 emulators |
| Chip | AI real-time voice changing has high CPU requirements; tested devices are Snapdragon 8 Gen 3 (about 300 ms measured at the standard preset) and Dimensity 9400 / 9500 (after enabling NPU, the status line latency is comparable to Snapdragon 8 Gen 3, about 610–690 ms). For other chips, run "Performance test" first; if it cannot keep up, use the 0.5-second power-saving preset, or use "Sound Transfer" to have another phone do the voice changing |
| Storage space | The installer is about a few dozen MB; each voice needs another few dozen MB; the file voice-changing sentence-level model is about 75 MB; text-to-speech models must be downloaded separately |
| Other | Real-time injection requires one of Shizuku, ROOT, or the system permission module; headphones are recommended |

> Starting from the 2.1 beta, Snapdragon platforms can offload the vocoder and HuBERT to the NPU for acceleration (see [Advanced Parameters](#advanced-parameters)); starting from 2.1.4-alpha.7, Dimensity (Android 12 and above) can offload the vocoder to the NPU, and later HuBERT / pitch as well (testing). With everything enabled, measured status line latency: Dimensity 9400 (MT6991) 688 ms foreground / 666 ms background, Dimensity 9500 (MT6993) 682 / 668 ms, comparable to Snapdragon 8 Gen 3 (foreground 610–646 ms); before enabling NPU, foreground was 827–986 ms and 857 ms respectively. Other chips use CPU only. GPU is not used.

---

## Installation and Updates

### Download and Install

1. Open [GitHub Releases](https://github.com/danzfadlullah/MicMask-Plus/releases/latest).
2. Download the file named `MicMask-<version>-android-arm64-v8a.apk`.
3. Open the APK on your phone to install. If the system prompts "Unknown sources", follow the prompt to allow your browser or file manager to install apps.

### In-App Updates

Open **Settings → Other → About MicMask**:

- **Check for updates**: Tap to check immediately; if a new version is available, the release notes will be shown; after downloading, tap "Tap to install".
- **Receive beta versions**: When enabled, alpha / beta / rc test builds and stable releases are all pushed; new features arrive earlier but may be unstable; when disabled, only stable releases are pushed.
- **Check at startup**: Even when disabled, forced updates are still checked.
- **Download mirrors**: When GitHub is unreachable, mirrors are speed-tested and selected automatically; you can also add mirrors manually here.

### Upgrade Notes

- Install over the existing app to upgrade; voices, presets, and settings are preserved.
- If real-time voice changing behaves abnormally after upgrading, stop voice changing and start it again (the new version restarts the injection service). If voice changing continues after you exit the app and will not stop, tap **Settings → Other → Stop injection**.

### Backup and Restore

Before switching phones, reinstalling, or clearing data, you can back up your customizations to a single file and restore them with one tap later. Location: **Settings → Other → Backup and Restore** (below "Battery whitelist").

- **Back up to file**: Choose a save location (default file name `MicMask-backup-YYYYMMDD-HHMM.zip`), and a zip is generated. The file is stored only where you choose; **no network connection, no upload**. Uninstalling the app clears the app's own directory, so save it to a public directory such as "Downloads" (or copy it to a computer / cloud storage yourself), not under `Android/data`.
- **Included**: All settings (voice-changing parameters, AI advanced parameters, Run Mode, effective scope, floating window, appearance and language, Sound Transfer settings and saved devices, update settings, etc.), user presets, model repository addresses, voice aliases / ordering / pinned items, user-added sound effects (the 9 built-in preset sound effects are not backed up; they come with a fresh install), voiceprint enrollment (voiceprint threshold and voiceprint focus), and "Frequently used voices" for text-to-speech.
- **Not included**: Models and voice files (large; re-download from the model repository or re-import after restoring; settings such as voice names and aliases are preserved and will automatically match once the voices are back), logs, crash records, recordings, file voice-changing output, tutorial cache, remote connection plugins, as well as speed test results, device identifiers, privacy consent, and other state that belongs only to this phone (please re-run the speed test after switching phones).
- **Restore from file**: Choose a previously backed-up zip; the backup time, version, and content summary are shown first; after confirmation, it **overwrites** the current settings, presets, sound effects, voiceprints, and frequently used voices on this phone (already downloaded models are unaffected); when finished, restart the app as prompted. If voice changing is running, it is stopped automatically first.
- Restoring a backup made with a newer version to an older version will show a warning; settings the older version does not recognize are ignored, and the rest are restored as usual. Files that are not MicMask backups or have been corrupted are rejected outright, and nothing is written.

---

## Runtime mode

Switch it in **Settings → Runtime mode**. You cannot switch while voice changing is running; stop voice changing first.

The runtime mode decides how MicMask feeds the voice-changed audio into the "microphone" of apps such as WeChat, QQ, and games. If Shizuku or ROOT is available, do not use Normal mode.

### Shizuku mode (recommended)

- **Best for**: phones without ROOT; almost every scenario, such as WeChat / QQ calls, in-game voice chat, live streaming, and recording.
- **Requires**: Android 10 or later, with Shizuku installed and started.
- **Result**: the other side hears only the changed voice, not your original voice. Supports **real-time AI voice changing, Basic voice changing, and Virtual sound card**.

Setup steps:

1. Install Shizuku: download it from the [Shizuku website](https://shizuku.rikka.app/) or an app store (you can also download the latest version from a cloud drive on the MicMask website's [downloads page](https://micmask.taocrypt.com/resources/#shizuku)).
2. Start Shizuku:
   - **Android 11 and later**: turn on "Wireless debugging" in Developer options, choose "Start via wireless debugging" in Shizuku, and pair as prompted.
   - **Android 10**: connect to a computer and run the start command Shizuku gives you with adb.
   - A rooted phone can also start Shizuku directly with Root.
3. Go back to MicMask, tap **Settings → Runtime mode → Shizuku mode**, and choose Allow in the Shizuku permission dialog.

> If Shizuku was started via wireless debugging, **you need to start Shizuku again after rebooting the phone**. On some systems it also stops when WLAN is turned off or wireless debugging is disconnected, and needs to be started again.

Common issues: no response from voice changing after a reboot → open Shizuku and start it again; no permission dialog appears → grant MicMask permission in Shizuku's "App management".

### ROOT mode

- **Best for**: phones that are already rooted (Magisk / KernelSU / APatch) and do not want to install Shizuku.
- **Requires**: ROOT permission.
- **How to use**: **Settings → Runtime mode → ROOT mode**, then allow it in the permission dialog from your ROOT manager. It works the same as Shizuku mode, and you do not need to do anything else after rebooting.
- This is an experimental feature; if it does not work well, switch back to Shizuku mode.

### Normal mode (no authorization needed)

- **Best for**: trying it out when you have neither Shizuku nor ROOT for now.
- **Requires**: nothing at all.

Voice changing and sound effects play through the **speaker**:

- AI voice changing and Basic voice changing become a "**record a line, then play it back**" flow: hold the button to record a line, release, and it converts automatically and plays from the speaker. You can also hold to record in the floating window. The AI voice changing "Post effects" do not apply here.
- Virtual sound card is unavailable.
- Because the sound goes through the speaker, **the other side may hear your original voice as well**. This suits temporary use when Shizuku is not an option.

### MicMask module (optional on rooted devices)

Each Release ships with `MicMask-<version>-privapp-module.zip`; install it in Magisk / KernelSU / APatch with "Install from storage" and reboot the phone. You can also download it from the official module download page (https://micmask.taocrypt.com/module/) after reading the full disclaimer. Tapping "Download module" in the "This phone cannot use Shizuku injection" dialog opens that page directly. The module provides two features:

- **System permission mode**: for models where shell lacks audio routing permission (for example some Android 11 Xiaomi phones). After flashing, a "System permission mode" dropdown appears below **Settings → Runtime mode** (it turns on automatically the first time it is detected); injection then runs inside the app's own process and no longer needs Shizuku or su. A few systems need one more reboot for it to take effect.
- **In-process audio feed (module 2.0)**: turn it on in **Settings → Runtime mode**, and tick the apps you want to voice-change in "In-process audio feed target apps" (none are selected by default; when none are selected, ordinary injection is still used). The changed voice is delivered straight to the places where these apps read the recording.
  - **After ticking, you must restart those apps for it to take effect**: the module only loads when an app starts, and persistent background apps such as WeChat and QQ were already running before you ticked them, so without a restart they still get your original voice. When you tick apps or open that list, MicMask lists the apps that "must be restarted to take effect"; tap "Restart all" to end them (requires ROOT), and they take effect once reopened.
  - If an app is recording during voice changing but is not connected, the status line names that app and prompts you to restart it.
  - A game's anti-cheat may detect code loaded in-process, so consider carefully before ticking a game.
- **The module must match the app version**: after upgrading the app, if "In-process audio feed (module)" or the status line says "Module version does not match the app", re-flash the module zip from the same Release and reboot the phone (from 2.1.1-alpha.23 the module is build 3, and from 2.1.4-alpha.5 it is build 4). An old module with a new app may lack fixes and show garbled statistics.
- **Update the module in the manager** (from build 4): the module carries an update URL, so when "Update" appears in the Magisk / KernelSU / APatch module list, **first update the app to the same version**, then tap update and reboot (flashing the module copies the app already installed on the phone). A beta module only offers beta updates, and a stable module only offers stable updates.
- **Boot-loop protection** (from build 4): the module records every boot and backs off automatically when a boot goes wrong, so you do not need to enter safe mode:
  - If the previous boot **did not complete** (stuck on the boot screen for more than 45 seconds before a forced reboot, or the system processes system_server / zygote restarted more than twice during boot), the module automatically **turns off "System permission" and "In-process audio feed"** on the next boot (no privileged system app is mounted and in-process audio feed is not loaded); everything else proceeds as usual and the phone boots normally. On Magisk this takes effect within the same boot, ahead of Magisk's own "disable all modules and turn off Zygisk on the third failed boot in a row".
  - If booting **still fails** after these two are turned off, the module is **disabled entirely** on the next boot (shown as disabled in the manager).
  - If the phone stays on the boot screen with system processes restarting repeatedly (rebooted 3 times before finishing boot), the module **reboots the phone once on its own**, and the next boot is handled as described above; it reboots on its own at most 2 times per hour. If it is completely frozen, it does not reboot on its own, and you need to hold the power button (or power + volume up) to force a reboot.
  - Opening MicMask shows "The last boot was abnormal, the module was automatically downgraded", stating the time and a guess at the cause; you can **export logs and report**, **restore system permission only**, **restore in-process audio feed only**, **restore everything**, or **keep it off**. Restoring requires ROOT authorization and takes effect after rebooting; it is best to restore one item at a time, confirm the phone boots, and then restore the other. You can reopen this dialog later in **Settings → Runtime mode → Module self-rescue**. Re-flashing the module in the manager restores everything.
  - The module can only handle problems that occur after it can run: a hang in an earlier stage (kernel, partition mounting), or a cause unrelated to MicMask (for example two sets of Zygisk enabled at once), still has to be handled with the manager's safe mode; see [Common issues](#stuck-at-boot--endless-reboots-the-module-disabled-itself).
- **In-process audio feed is never loaded into critical system apps** (from build 4): SystemUI, the launcher, Google Play services and its processes, Google services framework, Play Store, Phone, Call management, Settings, permission controller, network stack, Bluetooth, NFC, system content providers, and so on are no longer listed in the target app list; any that were selected are marked in red with a prompt to deselect them, and the module skips them outright.

---

## Three voice changing methods

You can switch between the three methods at the top of the **Voice** page in the bottom bar. **Only one is used at a time**: while AI voice changing is on, switching to the "Basic voice changing" or "Virtual sound card" page only turns the page, the page shows "Another mode is running", and the start button is greyed out; to change methods, first go back to the original page and stop, then start on the new page; or tap another method directly in the floating window and it hot-switches. The method that is running has a small dot before its title. The three methods save their parameters separately and do not overwrite each other.

Tip: double-tap the current tab in the bottom bar to scroll the page back to the top and collapse temporarily expanded content (such as "Show all" voices, advanced settings, and experimental features) back to its default state; groups you collapsed in Settings keep your choice.

To get "AI voice conversion + reverb / equalizer and other effects", you do not need to run two methods at once: on the AI voice changing page, set **Post effects** to "Basic voice changing" or "Virtual sound card", and the AI output then goes through that page's current effects (see [Post effects](#post-effects)).

### AI voice changing

- **Best for**: changing into another person's voice (male to female, female to male, a specific voice); works for WeChat / QQ calls, in-game voice chat, and live streaming.
- **Requires**: a voice model (downloaded from the model repository or imported by yourself); the better your phone's performance, the smoother it runs. Latency reference: measured at about 300 ms on a Snapdragon 8 Gen 3 at the standard tier.
- **How to use**: select a voice → adjust "Pitch shift" (with a female voice model for a male voice, usually +12; same gender, 0) → tap "Start".
- **Common issues**: choppy audio → run "Performance test" first; if that does not help, choose the 0.5s power-saving tier in "Advanced", or use audio relay to have another phone / computer do the voice changing; the first word gets cut off → lower the "Silence threshold". See [AI real-time voice changing](#real-time-ai-voice) for details.

### Basic voice changing

- **Best for**: phones with average performance that want voice changing with almost no latency (pitch up/down, loli, uncle, robot, and other effects), without needing to sound like a particular person.
- **Requires**: no model.
- **How to use**: choose a voice preset, or adjust the pitch and timbre yourself → tap "Start".
- **Common issues**: it sounds about the same as your original voice → check whether the "Original" preset is selected and whether the pitch is 0.

### Virtual sound card

- **Best for**: singing and live streaming, adding reverb, equalizer, compression, and other effects without changing whose voice it is.
- **Requires**: Shizuku / ROOT mode (unavailable in Normal mode); headphones recommended.
- **How to use**: choose a scene preset, adjust the knobs and faders as needed → tap "Start". Double-tap a knob or fader to reset it.
- **Common issues**: howling when monitoring is on → wear headphones, or turn monitoring off.

---

## First-time setup flow

1. **Agree to the instructions**: on first launch a data collection notice and disclaimer appear; read them and agree (you can choose whether to take part in anonymous statistics).
2. **Grant microphone permission**: when you start voice changing or recording, allow recording as the system prompts.
3. **Choose a runtime mode**: prepare Shizuku as described in the previous section and authorize it (or use ROOT mode); if neither is available for now, use Normal mode.
4. **Get a voice**:
   - In **Settings → Model repository**, tap "Add repository" and enter a repository address you trust (models.json links, GitHub repository home pages, and CNB repository addresses are supported).
     When you add the official repository (address contains `Taocrypt/MicMask`), a notice appears once: the official repository's voices are maintained by the community and are for trial only, with no guarantee of voice changing quality; this project provides no additional voice models (especially unauthorized or copyrighted models). If you have an authorized voice, you are welcome to submit a PR to the repository, and you can also build your own repository following the repository spec. See the repository README for the full disclaimer.
   - Go back to **Voice → AI voice changing** in the bottom bar and download a voice from the "Model repository" list; or tap "Import model" to import a model from your phone (see [Importing voices](#importing-voices)).
5. **Set the scope**: **Settings → Voice settings → Scope**; the default "Automatic detection" is enough.
6. **Start voice changing**: in **Voice → AI voice changing**, select a voice and tap "Start" on the top card.
7. **Listen to it**: after voice changing starts, hold "Hold to record preview" to record a segment, release to play it back, and confirm the result; you can also turn on "Real-time monitoring" and listen through headphones.

---

## Real-time AI Voice

Location: bottom bar **Voice Changer** → switch to **AI Voice** at the top.

### Downloading voices and the model repository

- The **Model repository** at the bottom of the page lists the voices in the repositories you have added. You can filter by category (Male voice / Female voice / Anime / Other), search, and filter by repository. Just tap download; when the download finishes the voice appears under **Local voices**.
- **Preview** (shown only when the repository provides previews): below the categories, choose **Male source material** or **Female source material** (your last choice is remembered), then tap **▶ Preview** on a voice card to hear the same recording converted with that voice, without downloading the whole voice first.
  - A card may read something like "Male source material +12": the number is the pitch (in semitones) used when the preview was generated. Male material with a female voice is usually +12, female material with a male voice usually −12, and same sex is 0; you can use it as a reference when setting **Pitch shift** for your own use.
  - **▶ Original** in the top-right corner plays the recording before conversion, for easy comparison.
  - Progress is shown during playback; tap again to stop. Only one clip plays at a time, and tapping another preview, leaving the AI Voice page, or switching to the background stops it.
  - Previews play at media volume through the phone speaker or headphones and are **never sent to the microphone**; they can be heard even while voice changing is running (when using the speaker the microphone may pick them up, so headphones are recommended).
  - The first tap downloads that clip from the repository (about 90 KB); after its sha256 and size are verified it is stored in the app cache and plays directly afterwards. If the repository updates a preview, it is downloaded again automatically. A failed download shows the reason, and you can tap again to retry. When several repositories are added, the same preview falls back from one repository to the next in order.
  - Previews are generated offline by the repository maintainer using the app's default parameters, so they may differ slightly from real-time voice changing on your phone (NEON / NPU vocoder, FCPE pitch, noise reduction, retrieval and other settings). Use them only as a reference when choosing a voice.
- Repositories are managed in **Settings → Model repository**:
  - **Add repository**: enter a display name (optional) and the repository address or models.json link. When you tap save, the manifest is checked first: a red ✕ means it cannot be used (cannot be opened, is a web page, malformed JSON, missing fields, empty manifest, already added), and a yellow ⚠ means it works but is non-standard (duplicate voice IDs, missing sha256 / size, and so on); if everything checks out you can tap **Add anyway**. Extra spaces, Chinese punctuation, and mistyped protocol headers in the address are corrected automatically.
    - When opened, if the clipboard contains repository text shared by someone else or a repository link, it is filled in automatically (the field shows "Filled from clipboard"); if it has already been added, nothing is filled and "Repository from clipboard already added" is shown.
    - When adding or switching to an unofficial repository, an **Add unofficial repository** dialog appears first: MicMask cannot review third-party repository content, so nothing is saved until you confirm **I understand the risks, continue adding**.
  - Press and hold ⋮⋮ to drag and reorder; repositories higher up take priority. Tap an entry to change its display name, delete it, or **Share** / **Copy** it for someone else (after they copy it, it is filled in automatically in **Add repository**). The switch on the right enables or disables it.
  - **Refresh all** fetches the manifests again. Tapping again while a fetch is running does not start another one, and tapping within 10 seconds of finishing only shows a "try again later" message. On success it shows how many voices were fetched; tap **View** to go straight to **Voice Changer → AI Voice**.
  - The optional FCPE pitch model (AI page **Advanced → Inference backend → Pitch algorithm**) is also downloaded from the repositories here; it is not downloaded automatically with voices.
- Repositories are maintained by the community; only add repositories you trust and are entitled to use.

### Local voices

- Tap a voice to select it; **you can switch voices directly while voice changing is running**. The status line shows "Switching to X…" and the new voice takes effect once the switch completes. When the vocoder is set to NPU, the NPU vocoder for the new voice is prepared in the background first (the old voice keeps playing meanwhile and the status line shows "Preparing vocoder…"); once it is ready, the voice and its vocoder are swapped in together, with no intermediate period on the coarser CPU whole-graph path. The wait is at most 20 seconds; on timeout, playback starts on the CPU whole graph and switches over once ready.
- Press and hold ⋮⋮ on the left to drag and reorder; on the right there is **Pin / Unpin** and three icons: edit (change display name), share (export voice), and delete.
- Voices marked **Compatibility mode** are w-okada format ONNX files imported directly; they are slower (see [Importing voices](#importing-voices)).
- With **Per-voice configuration** enabled, a voice whose grey subtext below the name includes **Configured** already has its own set of settings; see [Per-voice configuration](#per-voice-configuration) below. Long names wrap (up to 3 lines).
- When there are more than 8 voices the list collapses automatically: only the first 6 are shown (the currently selected voice is always shown). Tap **Expand all** below to see them all, or **Collapse** to fold it back. Pinned voices come first and stay visible when collapsed.
- **Performance test** button: takes about 1–2 minutes. After measuring the device it adopts settings automatically: the tier is set to auto, the fastest vocoder (ORT / NEON / NPU) and HuBERT backend are chosen, and then several combinations of feature / synthesis thread counts are tried within the limit "the two stages together do not exceed the number of big cores", picking the most stable one (measured the way you normally run: with **Allow speed test to compare core allocation** on, it binds to big cores; the current thread settings are compared as a baseline too, and serial stages are counted as the sum of their two durations). As soon as the vocoder and HuBERT tests finish, a dialog shows which settings were adopted while the thread trials continue in the background (the button shows "Trying threads…" and the status line shows which combination is being tried). When they finish, the fastest combination is adopted automatically: if the result window is still open it updates there, otherwise a notification appears and the window is not shown a second time. If you tap **Start** while threads are still being tried, voice changing begins automatically once the current combination finishes and the search ends (adopting the fastest combination measured so far); voices cannot be switched during this time. Do not switch to the background while testing. On Dimensity (MediaTek) devices this button performs a **joint speed test** (using built-in voices to compare multiple configurations; see the notes in [Advanced parameters](#advanced-parameters)), and there is a separate **Clear current speed-test configuration** below.

### Per-voice configuration

**Master switch (off by default)**: the **Per-voice configuration** switch above **Restore defaults** in **AI → Advanced**. It has been off by default since 2.1.4-alpha.5, and stays off when you upgrade.

- **When off** (as before this feature existed): all voices share one set of pitch, gain, formant, retrieval and other settings; switching voices does not change these values, and no configuration prompt appears. **Configured** is not shown in the voice list. Exported voices do not carry a configuration (the export dialog has no such option). When importing a voice pack that includes a configuration, if this device has no configuration for that voice yet it is stored (but not applied); if one already exists the local one is kept without asking. **Restore defaults** only restores this shared set, and there is no **Also clear the individual configuration of all voices**. Settings previously stored per voice are **kept, not deleted**, and are still there when you turn the feature back on (deleting a voice still deletes its settings along with it).
- **When on**: if the current voice already has its own settings they are applied immediately; if not, your settings at this moment are used as its settings. From then on the rules below apply.
- **When switching from on to off**: the values currently in use (that is, the settings of the current voice before turning it off) are kept as the shared settings for all voices.

With it on, each voice remembers its own set of settings, and they are applied automatically when you switch voices:

- **Remembered per voice**: pitch shift, volume gain, formant (including formant algorithm), retrieval ratio, unvoiced segment protection, loudness following, pitch algorithm (RMVPE / FCPE), and phase lock.
- **Shared by all voices**: tier, silence threshold, feature / synthesis threads, vocoder, NPU, input / output noise reduction, big-core binding, scheduling diagnostics, post effects, and the remaining settings.
- **When switching voices**: the current voice's settings are first saved back to it; if the new voice has its own settings they are loaded automatically, with "Configuration for this voice loaded automatically"; if not, the previous voice's settings at that moment are carried over and stored as its starting settings, with "This voice has no separate configuration yet; the settings of the previous voice are in use". After that the two voices change independently without affecting each other. The same applies when switching during voice changing: the settings are applied once the new voice starts playing (if phase lock or the retrieval ratio differs from the previous voice and a speed-test configuration is in use, it reloads once more, pausing about 1–3 seconds).
- **The "Configured" marker**: in the local voice list, a voice that already has its own settings shows **Configured** in the small text below its name (the line with size, "In use", and so on). The first time you open this version after upgrading, only the currently selected voice gets a configuration from your current settings; other voices get one the first time you switch to them, following the rules above.
- Deleting a voice deletes its settings too. Settings are included in **Backup and restore**.
- Voice presets (the ★ presets on the Basic Voice / Sound Card pages) only change Basic Voice pitch and effects; they do not affect the per-voice settings of AI Voice.

**Restore defaults** (the following applies when the switch is on; see above for when it is off): **Restore defaults** at the bottom of the Advanced page shows a confirmation dialog first. After you confirm, the advanced parameters are restored to their defaults as before; the current voice's formant (including algorithm), retrieval ratio, unvoiced segment protection, loudness following, phase lock, and pitch algorithm return to their default values and are saved back to the current voice, while **pitch shift and volume gain stay unchanged**, and other voices' settings are untouched. Checking **Also clear the individual configuration of all voices** in the dialog (unchecked by default) deletes every voice's settings; the current voice then rebuilds its own settings from the values restored above (pitch shift and volume gain unchanged), and slider changes are recorded in it as usual afterwards. Only the current voice keeps the **Configured** label; other voices rebuild theirs by "carrying over" when you next switch to them.

**Export and import** (the following applies when the switch is on): when sharing (exporting) a voice, **Include this voice's configuration** is off by default; turn it on when needed so that the voice's settings are written into the export package (the switch is greyed out if the voice has no settings of its own yet). When the package is imported on another phone the settings are stored as that voice's configuration (and applied immediately if the voice being imported is the current one); if that phone already has different settings for the voice, a dialog lets you choose **Overwrite** or **Keep local**. Older MicMask versions ignore this configuration when importing a new export package, and the model import is unaffected.

### Pitch shift (semitones)

The slider ranges from -12 to +12 semitones and provides three shortcut buttons:

| Button | Value | Suited to |
| --- | --- | --- |
| Male→Female | +12 | A male voice using a female voice. Use +12 if it sounds too deep, go back to +10 if too shrill |
| Same sex | 0 | Your voice and the voice are the same sex. Fine-tune by ±1–3 if it sounds muffled or shrill |
| Female→Male | -12 | A female voice using a male voice |

+4 to +9 fall in between and suit an androgynous voice, or a boyish / deep female voice effect.

### Volume gain

Raise it if the other person hears you too quietly; lower it if the sound is harsh or distorted. It can be adjusted in real time while voice changing is on; tap **Reset** to restore it.

### Post effects

Location: below **Volume gain** on the AI Voice page. Choose one of three; the default is **None**:

- **None**: no effect is added to the AI output (as before).
- **Basic Voice**: applies the current voice parameters from the **Basic Voice** page (thickness, clarity, brightness, de-muffle, rasp, space, noise floor suppression, and the other effects in the selected voice preset). **Only the voice is used, not the pitch** — Basic Voice's **Pitch** and volume gain do not take part; use **Pitch shift** on the AI page for pitch and **Volume gain** on the AI page for volume.
- **Virtual Sound Card**: applies all current knobs and faders on the **Virtual Sound Card** page (reverb, echo, EQ, compression, and so on); the volume is the sound card output plus **Volume gain** from the AI page.

There are no separate parameters: once selected, the name of the preset being applied is shown below; tap **Adjust parameters ›** to jump to the corresponding page (this only switches pages and does not change the voice-changing mode). Switching options during AI voice changing, or changing parameters on the corresponding page, takes effect **immediately** without reloading the model.

- If the selected source has the **noise gate** (noise floor suppression) on, a "may cut word endings" hint appears: the endings of the AI output are relatively quiet and are easily cut off by the noise gate; if you do not need it, turn the noise gate all the way left (off) on the corresponding page. It is not turned off for you automatically.
- In AI mode the floating window has a **Post** button: each tap cycles through **Post** (None) → **Basic** (Basic Voice) → **Sound card** (Virtual Sound Card); the button text is the current option, and a highlighted color means it is being applied. With **Basic** or **Sound card** selected, an extra row with the matching presets (including your own ★ presets) appears below the voice row; tap one to apply it to the AI output immediately.
- **Not supported**: Basic mode (no Shizuku, "record a sentence, play a sentence") and the **Voice for the other party** side of call relay (the end that changes the other party's voice) do not use post effects. Shizuku, ROOT, and system permission modes (including in-process audio supply) all support it.
- The setting is included in **Backup and restore**.

### Advanced parameters

Tap **Advanced Expand ▾**. Items you have changed show **Customized**, and **Restore defaults** resets them all at once (including collapsed experimental features; a confirmation dialog appears first, and pitch and gain are unchanged; with **Per-voice configuration** on, the voice-related items are only restored for the current voice — see [Per-voice configuration](#per-voice-configuration)).

When expanded, the items are grouped into four sections by function, with the commonly used ones first, and within each section also ordered by how often they are used:

| Group | Contains (top to bottom) |
| --- | --- |
| Performance and latency | Tier, feature threads / synthesis threads |
| Sound quality and voice | Silence threshold, retrieval ratio (index), unvoiced segment protection, input noise reduction, output noise reduction, retrieval entry limit (on import) |
| Inference backend | Vocoder (Dimensity / Snapdragon have an extra **NPU**), pitch algorithm, **HuBERT / pitch on NPU** (available on both Snapdragon and Dimensity), and NPU components (shown only on Snapdragon) |
| Experimental features (collapsed by default) | Scheduling diagnostics (scheduling mode, input backlog handling, bind inference to big cores, tighten performance hint target (ADPF), fall back to NEON when NPU validation is insufficient), loudness following, formant, phase lock, first-sentence buffer protection (experimental, Snapdragon only), NEON merged computation (experimental), experimental: joint CPU/NEON speed test (shown only on non-Dimensity devices using PR #3 scheduling). If any of these is changed while collapsed, **Customized** appears next to the title |

Each item is described below.

**Tier**

| Tier | Description |
| --- | --- |
| Auto (default) | Picks the lowest-latency tier that runs stably based on the speed test, and drops to the power-saving tier automatically when audio keeps breaking up |
| Advanced 0.25s | About 0.1 seconds faster than standard: runs the standard-tier model once every 0.25 seconds, using about 20% more compute; recommended only for high-end flagships; falls back to standard 0.3s automatically if it cannot keep up |
| Standard 0.3s | Lowest latency; if the phone cannot keep up the audio breaks up, and it **does not drop tiers automatically** |
| Power saving 0.5s | About 0.2 seconds more latency, less compute, and less heat |

> Automatic tier drop: in **Auto** tier, if inference continuously cannot keep up (for example the phone throttles from heat, or the app being in the background causes CPU throttling), it switches automatically to the power-saving 0.5s tier to avoid breakups.
>
> After dropping, the 0.5s tier is trialed for a while to compare whether it really keeps up better: if it is slower or has more dropouts, the original tier is restored. If you happen not to talk much during the trial (not enough continuous speech to compare), it used to always restore the original tier; now it first checks whether the original tier was already consistently failing before the trial (more than half of the recent inference blocks exceeded the block length, or in the last minute there were 3 or more dropouts / lost blocks and more than a quarter of the blocks exceeded the block length). If so, the 0.5s tier is kept and it does not switch back.
>
> If a tier drop has already happened in the current session, later parameter changes in **Advanced** (such as threads or NEON merged computation) that require reloading the model reuse the 0.5s tier directly, instead of starting again from 0.3s and stuttering for a while before dropping. After you tap **Stop** to end the session (or switch voices), tier selection returns to the speed-test result. These are logged as "RVC_TIER_TRIAL action=KEEP reason=insufficient-speech-standard-overloaded" and "RVC_TIER_RESUME" respectively.

**Silence threshold**: sound below it is not sent to the model (saves power, removes the noise floor). Default -60. Lower it if the beginning of words gets swallowed; raise it if the environment is noisy or has background noise.

**Retrieval ratio (index)**: 0 turns it off; default 0.3. Higher values sound more like the original voice and let less accent or original voice leak through, but articulation may become blurrier. It can only be adjusted for voices imported with an `.index` retrieval index; without an index, "This voice has no retrieval index" is shown.

**Unvoiced segment protection**: 0–0.5, default 0.33, with 0.5 turning it off. When retrieval is on, unvoiced word onsets, consonants, and breath sounds use fewer retrieval features and keep more of their original features, reducing blurry articulation and breathy sounds being "sung" with a pitch; smaller values mean stronger protection. It has no effect when the retrieval ratio is 0. It takes effect when you release the drag; no reload is needed. **Unvoiced segment protection** in file voice conversion is a separate setting, and the two do not affect each other.

**Input noise reduction / Output noise reduction** (experimental, both off by default): input noise reduction suppresses continuous background noise (fans, electrical hum) before it reaches the model, so the model does not "sing" it; it is especially useful after switching to accessibility recording, where system noise reduction no longer applies. Output noise reduction removes hiss from the converted sound a second time, which may make the voice slightly muffled. Both can be toggled during voice changing. They are separate from **Noise reduction mode** (system echo cancellation + noise reduction) in **Settings → Voice changer settings**.

**Retrieval entry limit (on import)**: the maximum number of retrieval vectors kept when importing an `.index`: 10,000 (default) / 30,000 / All. More entries sound more like the original voice and use more memory (v2 uses about 30 MB per 10,000 entries); **All** is limited automatically according to the device's memory. It only affects later imports, so after changing it you have to re-import the `.index` for it to apply; the import completion message shows how many entries were actually kept.

**Feature threads / Synthesis threads** control how many threads are used to extract voice features and to synthesize sound respectively; **The system reports N available cores** is shown below. With the defaults of 3 / 4, the app lowers them automatically according to the device's cores (the two stages together do not exceed "number of big cores + 1"), so you normally do not need to change them. To set them manually: both stages run at the same time, so **their sum should not exceed the number of big cores**, otherwise work spills onto the little cores and actually becomes slower; if unsure, tap **Performance test** and let it compare. Manually set values are used as-is and no longer adjusted automatically. Changing the tier or threads during voice changing reloads the model, causing a pause of a few seconds.

On Dimensity devices, **AI → Performance test** compares CPU and NEON using the same built-in voice. Results are saved per current voice, model version, and available cores. Run the test while voice changing is stopped. Other platforms do not need it by default and keep using the original performance test; if you want to try it, expand **Advanced → Experimental features** and tap **CPU/NEON experimental speed test** under **Experimental: joint CPU/NEON speed test (not needed by default)**, where the results can also be cleared (on Dimensity devices **Clear current speed-test configuration** is below **Performance test**). The single test run first is only used for screening; the final tier is chosen by continuous output, pending-mix backlog, and throughput.

The measured configuration depends only on the tier, feature / synthesis threads, **Allow speed test to compare core allocation**, the vocoder (including HuBERT NPU and NEON merged computation), whether retrieval is on, and the model version: changing these invalidates the configuration and reloads. Silence threshold, retrieval ratio, loudness following, formant, phase lock, noise reduction, voiceprint threshold / voiceprint focus, echo cancellation, recording source, and pitch algorithm can all be adjusted during voice changing without invalidating the configuration. With a speed-test configuration, switching voices during voice changing is also a seamless hot swap: a voice that has not been tested reuses the current configuration, and only when it has been tested with a different result does it pause and reload with the new configuration. Upgrading the app does not invalidate speed-test results; only a system update or a change in ONNX Runtime version requires retesting (exception: this version changed the speed-test rules, so previous speed-test configurations are invalidated once after upgrading; the app notifies you and you can retest if needed).

**NEON merged computation (experimental)** in **AI → Advanced → Experimental features** (used with **Inference backend → Vocoder**) is off by default and generally does not need to be turned on. It merges several steps of sound synthesis into one, which may reduce stuttering a little and lower latency slightly. It applies when **Auto** or **NEON** is selected, the device supports FP16, and audio validation passes. It falls back if the device does not support it or validation fails. The block length, inference time, and pending-mix time in the interface are independent of one another; the latency from speaking to the other end receiving audio can only be measured by recording on both ends.

**First-sentence buffer protection (experimental)** in **AI → Advanced → Experimental features** is shown only on Snapdragon phones, is off by default, and is shared by all voices (not remembered per voice). Try it if the first sentence gets swallowed after you start speaking following a period of silence: during silence the output buffer keeps a little more (about the "feature + synthesis" time plus 70 ms, up to one block length), so a late first inference does not cause a dropout. The cost is a slightly higher latency when speaking after silence, at most about one block length. It takes effect immediately; **Restore defaults** turns it off. The "voice parameters" log line ends with "first-sentence buffer protection = on / off".

**Scheduling diagnostics** (since 2.1.1-alpha.31, in **Advanced → Experimental features**): for troubleshooting stuttering, increased latency, and poor articulation; it normally does not need to be touched. **Defaults differ between Snapdragon and Dimensity**:

| Item | Snapdragon and others (non-Dimensity) default | Dimensity default |
| --- | --- | --- |
| Scheduling mode | Auto → 27 scheduling | Auto → PR #3 scheduling |
| Input backlog handling | Off | 3 blocks |
| Bind inference to big cores | On (takes effect under 27 scheduling) | On (not used under PR #3 scheduling normally; left to the system) |
| Tighten performance hint target (ADPF) | Off (target is the whole block) | On (60% of block length) |
| Fall back to NEON when NPU validation is insufficient | Off | On (on Dimensity it only applies when the vocoder is set to NPU) |

- **Scheduling mode**: Auto / 27 scheduling / PR #3 scheduling. **27 scheduling** is the same as 2.1.1-alpha.27: binds to big cores and allocates threads by alpha.27's rules; when processing cannot keep up it drops that block and fills in a stretch of silence (latency does not accumulate); it does not use the speed-test configuration; and on the injection side it does none of PR #3's recording silence trimming or start buffer handling. **PR #3 scheduling** is a Dimensity optimization: it leaves scheduling to the system, uses the joint speed-test configuration, handles recording backlog and start buffering, and provides overload protection. In alpha.28–30, Snapdragon also went through part of the PR #3 changes, and users reported higher latency and worse articulation on Snapdragon, so from alpha.31 Snapdragon defaults back to 27 scheduling. Changing the scheduling mode reloads the model; after switching to 27 scheduling, Dimensity's **Performance test** also returns to the old speed test and the speed-test configuration is no longer used (it is not deleted, and is used again after switching back to PR #3 scheduling).
- **Input backlog handling**: what to do when inference cannot keep up and recordings pile up. Off = do nothing (27 behavior; under PR #3 scheduling latency may keep growing). 1.5 blocks / 3 blocks = when the backlog exceeds 1.5 / 3 blocks, first compress the pauses between sentences in the backlog (only pauses below the silence threshold and longer than 0.2 seconds are removed, keeping 60 ms at each end of a segment), and only drop the oldest speech segments if it still exceeds the limit (with a very short fade-out and fade-in at the seam). If the silence threshold stays at -60 dB in an environment with a noise floor, pauses are often above the threshold and cannot be compressed, so only speech segments can be dropped; setting the silence threshold to -45 to -40 dB lets pause compression work.
- **Bind inference to big cores**, **ADPF**, and **Fall back to NEON when NPU validation is insufficient**: see the individual items below. Their defaults follow the **scheduling mode actually in effect**: for example, if you force **PR #3 scheduling** on a Snapdragon device, these items that you have not changed separately use the defaults in the Dimensity column. **Restore defaults** resets these items together to auto and the device defaults.

**Bind inference to big cores (allow speed test to compare core allocation)** (formerly **Bind inference to big cores**; the same setting, whose switch state carries over after upgrading, on by default) controls two things. Normally (when there is no speed-test configuration): when on, inference is pinned to big cores, as in alpha.27 and earlier, reducing stutter caused by being scheduled onto little cores; it takes effect the next time voice changing starts. Under PR #3 scheduling (the Dimensity default) it is still normally left to the system (with automatic adjustment on top). This step did not take effect in alpha.28 and alpha.29 and is now fixed. During the speed test: only when on do the performance test (Dimensity) and **CPU/NEON experimental speed test** also compare "pinned to the faster cores", "different cores for features and synthesis", and system scheduling, and on non-Dimensity devices "the usual big-core binding" itself is also a candidate (so the measured configuration is at least no worse than usual); whichever is more stable is stored in the speed-test configuration, and with a configuration the core allocation from it is used. When off, everything is left to system scheduling and an existing speed-test configuration no longer applies. When big and little cores cannot be distinguished (for example a chip with only performance cores), system scheduling is used too.

**Vocoder**: how the final stage of the synthesizer runs.

| Option | Description |
| --- | --- |
| Auto (default) | Tests several methods and picks the fastest |
| ORT | Runs the whole graph with ONNX Runtime on the CPU; best compatibility |
| NEON | Native fp16 kernel; requires a CPU with ARMv8.2 half-precision instructions |
| NPU | Runs on the Snapdragon NPU; each voice must be compiled the first time it is used, and it falls back to the CPU on error. Shown only on Snapdragon. On Dimensity (Android 12 and above) this is the Dimensity NPU (in testing; no component download needed, see below) |

The first time each voice uses the NPU, its audio is compared once with the original model (validation). If it differs too much (below 15 dB) the NPU is not used and the CPU is used as before; if it differs somewhat (15–20 dB), and **Fall back to NEON when NPU validation is insufficient** is on (in scheduling diagnostics; on by default under PR #3 scheduling, off by default under 27 scheduling), NEON is tried first, and if it measures as keeping up while loading (synthesis time no more than 75% of the block length) NEON is used — audio quality is almost the same as the original model, only with higher CPU load; if it cannot keep up, the ORT whole graph is used. In both cases an extra hint line appears below the status line, and when the ORT whole graph is used it says "audio quality may drop".

**Tighten performance hint target (ADPF)** (in scheduling diagnostics; off by default under 27 scheduling, on by default under PR #3 scheduling): during voice changing the app tells the system "how long each block's inference should take", and the system adjusts CPU frequency accordingly. When on, the target is 60% of the block length (180 ms in the standard tier), so the system is less likely to downclock on its own because "there is still headroom", and headroom remains when the phone heats up; turning it off restores the old whole block (300 ms), which may save more power but is more likely to fall behind. It takes effect immediately and does not affect the speed-test configuration. This item has no effect on system versions below Android 12.

**Pitch algorithm**: RMVPE (default) or FCPE.

| Option | Description |
| --- | --- |
| RMVPE (default) | Most stable, and the same as what most RVC voices are trained with |
| FCPE | Extracts pitch faster (about 1/4 of RMVPE in host tests, estimated to save 25–40 ms per block on phones), the model is only about 15 MB, and cold start is faster; its way of judging pitch is not exactly the same as RMVPE, so some voices may sound slightly different (pitch contour, breathiness) — switch back to RMVPE if you are not satisfied |

The first time you select FCPE you are prompted to download the model (about 15 MB, MIT licensed, from [CNChTu/FCPE](https://github.com/CNChTu/FCPE), converted to ONNX and quantized by MicMask). Like the HuBERT / RMVPE base models, FCPE is downloaded only from repositories you added in **Settings → Model repository** (the official repository already provides it; when several are added the higher one takes priority, and the next is tried if that fails). After download its integrity is verified and it is stored only on the device. If no repository has been added yet, or the added repositories do not have FCPE, you are prompted to add the official model repository first, and RMVPE is still used. If you no longer want it, tap **Delete FCPE model** (which switches back to RMVPE). Switching during voice changing takes effect immediately, with no pause and no voice reload; if the download finishes during voice changing, the app hands the model to the injection process before switching. If the FCPE model is missing or fails to load, RMVPE is used automatically and the log says so. It only affects real-time voice changing (including recording playback / call relay voice conversion); file voice conversion still uses RMVPE.

**Dimensity NPU vocoder** (since 2.1.4-alpha.7, in testing): when **NPU** is selected on a Dimensity device, the final stage of the synthesizer runs on the Dimensity NPU using Google LiteRT and the MediaTek runtime bundled with the app, with nothing else to download. The first time each voice (and each block length) is used, the app generates and compiles the model on the phone (about 5 seconds) and then compares its audio with the original model, with the same rules as Snapdragon; afterwards it loads from cache in under 1 second. If generation fails, compilation fails, or the comparison does not pass, it falls back automatically to NEON / ORT, and the status line shows which vocoder is in use as usual. During the testing phase **Auto** does not choose the Dimensity NPU; only selecting **NPU** manually uses it. If you run into problems, export logs and report them.

**HuBERT / pitch on NPU (Dimensity, in testing)**: Dimensity devices have a **HuBERT / pitch on NPU** switch under **Inference backend**. When on, content feature extraction (HuBERT) and pitch (the convolutional part of RMVPE; the GRU stays on the CPU, and this does not apply when the pitch algorithm is FCPE) run on the Dimensity NPU: the first time voice changing starts, the model is generated and compiled on the phone, taking about 10–40 seconds (about 13 seconds measured on Dimensity 9400+, about 36 seconds on Dimensity 9500), during which there is no sound and the status line shows "Preparing NPU feature model"; it also uses about 1.2 GB of storage. After generation it is compared once with the CPU version, and if it does not meet the bar or an error occurs, the CPU is used automatically; afterwards it loads from cache in under 1 second. It is mainly used to reduce dropouts at the start of speech in the 0.25 / 0.3 second tiers. It is fine to stop voice changing, exit, or swipe the app away during preparation; compilation continues next time and is not treated as "not supported on this device". Only if compilation actually crashes the voice-changing process, twice in a row, does the app remember that the device does not support it and stop trying.

**HuBERT / pitch on NPU (Snapdragon)** (off by default, in testing): content feature extraction runs on the Snapdragon NPU; when the pitch algorithm is RMVPE, its convolutional part also runs on the Snapdragon NPU (the GRU stays on the CPU). First use requires generating and compiling the model on the phone, about 10–40 seconds (about 15 seconds for pitch measured on 8 Gen3), and it uses about 400 MB of storage; if it is clearly slower than the CPU or fails validation it stays on the CPU automatically.

**NPU components**: NPU acceleration requires the Qualcomm QNN runtime. It is released under Qualcomm's own license, is not part of MicMask's open source, and is not distributed with the installer; the first time you enable it a Qualcomm license appears, and after you agree the app downloads the official packages from Maven Central or its domestic mirror and verifies each one, with resume support. The components live in `Android/data/com.taocrypt.micmask/files/qnn-<version>-<arch>`; if this directory is deleted by a cleanup app and cannot be created again, the download reports "Cannot create NPU component directory" together with the system reason, and you can download again after restarting the phone (in system permission mode it is stored in the app's internal directory instead). After the components are deleted, returning to the app shows **Not downloaded** again.

**Loudness following** (experimental, off by default): makes the converted volume follow the dynamics of the original, so speaking softly also comes out soft. 0 is off; higher values follow the original more closely. Raising it may reduce overall volume, which can be offset with volume gain.

**Formant** (experimental, default 0): leaves pitch unchanged and only alters how thick the voice sounds. To the right is thinner and brighter, to the left is thicker and deeper, range ±6. It takes effect while dragging, with no reload.

**Formant algorithm** (below the slider, default PSOLA):

- **PSOLA** (default): processes only voiced parts; uses almost no CPU and adds no latency; voiceless consonants (s, sh, f, and so on) are unchanged.
- **Envelope (experimental)**: estimates the whole spectral envelope (vocal tract shape) and shifts it as a whole, moving only the formants without changing pitch; voiceless consonants change too, giving a more consistent voice. The cost is higher CPU use (several dozen extra transforms per 0.3 second block; on-device timing still to be measured) and about 30 ms more latency (already counted in the status line's "latency about"). It does nothing and adds no latency when the formant is 0. If you get stuttering or dropouts, switch back to PSOLA to compare first. Switching takes effect immediately, with no reload.

**Phase lock** (experimental, off by default): makes the start and end phases of each synthesized segment line up, reducing the slight "tick tick" sound between blocks. Switching reloads the model; the first time it is enabled for a voice, the model is rewritten once on the device.

### Scope

Location: **Settings → Voice changer settings → Scope** (cannot be changed during voice changing).

- **Automatic detection** (default for new installs): any app that starts recording (voice calls, voice messages, in-game voice chat, speech recognition, and so on) gets voice changing, with no need to pick apps. MicMask's own recordings are excluded.
- **Manual selection**: only the selected **Target apps** get voice changing. Tap **Target apps** to open a list and tick apps; you can search, sort by name / install time, and show system apps. When no app is selected, the converted sound is only played back locally.

### Other switches in Voice changer settings

Location: **Settings → Voice changer settings**.

- **Input channel**: Auto (uses the headset mic when a wired / USB headset is connected) / Phone mic / Headset mic / Bluetooth headset.
  - With **Bluetooth headset** selected, the system puts the headset into **call mode**: video and music playing on the phone become **mono** (left and right channels merged) and sound quality drops noticeably (Bluetooth calls are only about 16 kHz). This is a limitation of the Bluetooth call protocol. An explanation appears the first time you select it. **Using the phone mic for input and the headset only for listening is recommended.**
  - **On demand** (shown only when Bluetooth headset is selected, off by default): when on, the Bluetooth call link is occupied only while a target app is recording; it is released 3 seconds after the target stops recording, and video / music return to stereo. When the target opens its mic the phone mic covers it first, and switches to the Bluetooth mic about 0.5–1.5 seconds later once the link is established, so **the very beginning of a press-to-talk message is the phone mic's sound**, and some headsets also play a notification sound or cut media audio briefly during the switch. Turn it on if you often watch video while voice changing; keep it off if you mainly send press-to-talk voice messages and want the headset mic from the start.
  - If Bluetooth headset is selected but it is not connected / no Bluetooth mic is found, it falls back automatically for this session and tears down the call link opened for Bluetooth (so the headset does not stay in call mode).
- **Noise reduction mode**: on = echo cancellation + noise reduction (call recording); off = raw microphone, prioritizing audio quality. Switching during voice changing restarts voice changing.
- **Real-time monitoring**: sends the converted sound to the headphones. **The speaker causes feedback howling, so wear headphones**; if none are worn, a confirmation appears when turning it on.
- **Compatible recording**: on some devices MicMask's recording fails, and compatible recording is then enabled automatically; turning this switch on always uses the compatible method. Try it if you see "no microphone data after starting voice changing".
- **Floating window switch**: see [Floating window](#floating-window).

### Voiceprint recognition

Location: **Settings → Voiceprint recognition**; it only affects real-time AI voice changing. Choose one of three modes: Off (default) / Voiceprint threshold / Voiceprint focus (Alkove).

- **Voiceprint threshold**: first enroll a voiceprint (about 10 seconds; enrolling with voice changing on is more accurate because it uses the same audio path as actual voice changing). Every speech segment afterwards is compared with your voiceprint for similarity: above the **pass threshold** it is judged to be you and converted normally; below the suppress threshold (pass − 0.07) it is judged to be someone else and the converted sound is attenuated by 20 dB; in between, the previous decision is kept, and it passes for another 0.7 seconds after you finish speaking.
- **Suggested threshold**: your own similarity varies a lot between phones and environments (on some devices it is only 0.4–0.6). After enrolling a voiceprint, turn on the voiceprint threshold and speak normally; once 20 similarities of your own speech have accumulated, **Suggested pass threshold** appears below the pass threshold: it takes the lower end of these similarities (the 10th percentile), subtracts 0.05, rounds down to a multiple of 0.05, and falls within 0.25–0.70. The threshold only changes when you tap **Adopt**; **your threshold is never changed automatically**, and when it already equals the suggestion it shows **Adopted**. The suggestion is calculated only from the first 120 similarities after enrollment, so if others speak a lot during that period the suggestion will be too low; reaching the lower bound of 0.25 means your own similarity is low to begin with, and re-enrolling with voice changing on in the environment you normally use is recommended. The suggestion is recalculated after you re-enroll your voiceprint.
- If your own words are often suppressed: first check whether there is a suggested threshold and adopt it, or lower the pass threshold manually. If other people's voices leak through: raise it.

---

## Importing voices

MicMask **does not include any voice models**. There are three ways to get them:

### 1. Download from the model repository (recommended)

See the previous section. Voices in repositories have already been converted to a streaming format suited to real-time inference on phones, so they work right after download and are the fastest option.

### 2. Import RVC .pth directly on the phone (optionally with .index)

This suits the case where all you have is the `.pth` (and `.index`) files produced by RVC training.

1. Put the `.pth` file and the matching `.index` file on the phone.
2. In **Voice Changer → AI Voice** tap **Import model**, and in the file picker **select both the `.pth` and `.index`** (long-press to multi-select).
3. The app generates two real-time voices, **Standard tier** and **Power saving tier**, on the device and converts the `.index` into a compact retrieval index (10,000 entries kept by default; you can change this to 30,000 or all under **Retrieval entry limit** in **Advanced** on the AI page). This usually takes from tens of seconds to one or two minutes; do not exit during that time.

You can also use **Share** or **Open with** on the `.pth` file in QQ / WeChat / a file manager and choose **Import to MicMask** (see [Sharing and Open with](#sharing-and-open-with)).

Supported scope and limits:

- RVC v1 / v2 is supported at 32k / 40k / 48k sample rates, and **the model must include pitch (f0)**.
- Models without pitch, or with non-standard structures (such as a custom upsampling rate), are reported as unsupported.
- Old-format (non-zip) `.pth` files must first be re-saved on a computer with a newer PyTorch.
- It works without an `.index`, but **Retrieval ratio** cannot be adjusted. When importing an `.index` on its own, the file name must contain the voice name so the app knows which voice it belongs to.

### 3. Import a model zip or ONNX

- **Model zip / streaming .onnx**: a streaming model converted on a computer with the project's `tools/convert_rvc.py` (file names like `<voice>_stream_qdq.onnx` and `<voice>_stream_b50_qdq.onnx`), packaged as a zip or selected directly for import. This is the fastest and most recommended format.
- **Compatible ONNX**: RVC ONNX exported by w-okada voice-changer can also be imported directly, and the voice is marked **Compatibility mode**. It is the original whole-segment inference model and **much slower than the streaming version**: usable for recording playback conversion, but for real time it is only recommended on high-performance phones. Converting it to the streaming version with `convert_rvc.py` is recommended.

| Method | Speed | Retrieval (index) | Recommendation |
| --- | --- | --- | --- |
| Repository download | Fastest | Depends on the repository | ★★★ |
| Import .pth on phone (+ .index) | Fast (quantized on device) | Supported | ★★★ |
| Streaming zip / .onnx converted on a computer | Fastest | Depends on whether it is bundled during conversion | ★★ |
| Compatible ONNX (w-okada) | Slow | Not supported | ★ |

> Only import your own voice or models you are authorized to use; see [Disclaimer and model licensing](#disclaimer-and-model-licensing) for details.

---

## Basic Voice Change and Sound Card

### Basic Voice

Location: bottom bar **Voice** → switch the top tab to **Basic Voice**. Low-latency pitch shifting plus timbre effects; no AI model needed, so it is easy on phone performance.

- **Voice presets**: Original, Male to Female, Loli, Mature Female, Female to Male, Uncle, Monster, Robot, Telephone. You can switch between "▦ Grid / ☰ List" display.
- **Pitch and volume**: pitch (semitones) and volume gain.
- **Timbre**: Thickness (low frequency), Clarity (mid frequency), Brightness (high frequency), De-muffle (low cut), Rasp (excitation), Space (reverb), Noise floor suppression (noise gate).
- **Save as preset**: store the current parameters as your own preset (★). Long-press a ★ preset to share, rename or delete it; the share code starts with `MICMASK-PRESET:`, so you can paste it straight into a chat and send it to a friend, who only needs to tap "Import". Presets with the same name automatically get (2)(3) appended.

These parameters only affect Basic Voice mode and do not interfere with the sound card. When "Post effects" on the AI Voice page is set to "Basic Voice", AI output also applies the timbre settings here (without the pitch).

### Virtual Sound Card

Location: bottom bar **Voice** → switch the top tab to **Virtual Sound Card**. **Requires Shizuku mode**. Provides scene presets, space, dynamics, EQ / bus and other knobs and faders, suitable for singing, live streaming and similar scenarios. Double-tap a knob or fader to reset it. The monitoring switch is in Settings; speaker output will cause howling, so please wear headphones. When "Post effects" on the AI Voice page is set to "Virtual Sound Card", AI output also applies the parameters here.

---

## Floating Window

Open: **Settings → Voice settings → Floating window switch** (the first time, you need to grant the "Floating window / Display over other apps" permission).

- **Single tap** the floating ball to expand the control window: switch mode (AI / Basic / Sound card), pick a preset, view performance; **double tap** to open the app; **long press** to close the floating window.
- Tap a mode button to start, tap it again to stop; drag the floating ball to snap it to the edge.
- In the control window you can quickly toggle "Monitoring" and "Noise reduction" (in AI mode there is also a "Post" button, see [Post effects](#post-effects)), play sound packs and local audio (tap a clip to send it to the mic), and see battery temperature, memory, dropout count and more. After you turn off all sound packs on the "Voice" page, the whole "Sound packs" section is hidden in the control window (no blank space left); turning any pack back on restores it.
- Long-press "⤡" in the bottom-right corner of the control window and then drag to freely adjust width and height; double-tap "⤡" to restore the default size.
- Appearance settings (shown once the floating window switch is on): floating ball size, floating ball opacity, control window content scale, control window opacity, "Auto snap to edge and half-hide when collapsed" (after 3 seconds of no interaction, the floating ball slides halfway off the screen edge), and "Restore defaults" to reset everything in one tap.
- In Basic mode, you can also hold to record a sentence in the floating window, then release to convert it and play it through the speaker.

### Quick Settings Tile

Pull down the notification shade → edit quick settings, and drag the "MicMask" tile (the icon is MicMask's mask microphone) into the panel. Tap it to start / stop real-time voice change; the tile is lit while voice changing is active, and the small text below shows "Changing voice" or "Off".

- Stop: stops directly without opening the app.
- Start: the system requires the microphone foreground service to start in the foreground, so MicMask opens first and then starts; if it starts successfully and there is no prompt requiring your attention, it returns to the previous app automatically after about 1.5 seconds. Situations such as a missing model or unauthorized Shizuku stay in the app and show the original prompt.
- It uses the currently selected voice change mode and timbre, the same as the "Start" button on the Voice page.

---

## File Voice Change, Text to Speech and Sound Packs

### File Voice Change

Location: **Voice → AI Voice** page, at the bottom "More → File voice change". Converts a whole audio clip in one pass, based on RVC synthesis, with better sound quality than real-time voice change.

1. **Sentence-level model**: on first use you need to "Download sentence-level model online" (about 75 MB, synthesizer + retrieval index) or "Import model from phone" (zip or .onnx / .bin), then tap "Load model". Once loaded it stays in memory; tap again to free the memory.
2. **Input**: "Choose audio" (supports wav / mp3 / m4a / flac / ogg) or record directly with "Record"; you can also share audio from QQ / WeChat / a file manager to "Import to MicMask" and then choose "File voice change". Audio you have recorded or imported is kept in "Recording history". QQ / WeChat SILK voice messages are detected and you are prompted to transcode them first.
3. **Parameters**: pitch shift (male to female is usually +8 to +12), timbre retrieval (closer to the target timbre, a bit slower), retrieval blend ratio, silence protection (default 0.33). "Advanced parameters" contains speaker ID, splice overlap and inference threads; keep the defaults if you are not familiar with them.
4. Tap "Start voice change". Long audio is automatically split at the quietest points for processing, progress is shown in the notification shade, and you can "Cancel conversion" at any time.
5. **Result**: preview, export (saved to "Music/MicMask", WAV or M4A), add to a sound pack, set as pending send, send to mic. Recent results are kept in "Result history".

When you no longer need file voice change, you can "Delete sentence-level model" to free up space; the feature / pitch models shared with real-time voice change are kept.

### Text to Speech

Location: "More → Text to speech". Synthesizes speech from entered text, based on GPT-SoVITS, computed entirely on the phone; one sentence takes tens of seconds.

- On first use you need to download the synthesis model from the repository (only the missing files are downloaded) or import it from the phone.
- **Chinese only**; English and digits are ignored.
- You can choose an optional "Tone" (each tone comes with a reference recording whose intonation and rhythm are imitated) and "Speed"; advanced parameters include sampling temperature, Top-K, Top-P and repetition penalty, and the defaults are the most stable.
- Synthesis results can be previewed and sent to the mic; used ones go into "Frequently used voices", and rarely used ones are cleaned up automatically.

### Sound Packs and Local Audio

Location: bottom bar **Voice**.

- **Sound packs**: 9 built-in preset sounds (CC0 licensed). "Add sound" supports common audio such as mp3, m4a, wav, ogg and flac, and you can choose the group yourself; "Import sound pack" imports a `.mim3` shared by someone else (you can also share a `.mim3` directly to "Import to MicMask"); "Create sound pack" packages audio from the phone into a `.mim3` (saved to `Download/MicMask/<group name>.mim3`); the "Export" button to the right of each group title packages it for sharing.
- **Local audio**: import music or recordings from the phone; you can also "Share" audio from WeChat / QQ / a file manager to "Import to MicMask" and choose "Import local audio" (it is first copied to the app's private directory, keeping the original file name).
- **Repository clips**: sounds offered in the model repository list, downloadable directly.
- Tap a card to preview (speaker), tap "Send to mic" to play it to the other party. Sending to mic is layered on top of voice change; when not voice changing, it automatically opens the microphone channel in sound card mode. You can adjust the volume, turn on "Loop while sending to mic", and use "Stop all" to stop everything at once.
- Long-press a clip to enter multi-select, where you can delete or rename.
- "Speaker output while sending to mic" (one switch each for sound packs and local audio): plays a copy on this device at media volume (speaker or current headphones) while sending to the other party. **The real-time monitoring feed contains only your voice, not the effects**; turn this on if you want to hear the effects you send on this device; it still plays through the speaker while monitoring is on. Speaker output may be picked up by the microphone, so headphones are recommended.

> In Basic mode there is no microphone injection, so effects play through the speaker.

---

## Sharing and Open With

When you tap "Share" or "Open with" on a file in QQ / WeChat / a file manager, MicMask has a single entry point: **Import to MicMask**. The app routes files by type automatically:

| File | Destination |
| --- | --- |
| `.mim3` sound pack | Import sound pack, opens the "Voice" page |
| Model file (`.zip` / `.pth` / `.onnx` / `.index` / `.bin`) | Import timbre (same as "Import model") |
| Ordinary audio (mp3 / wav / m4a / ogg / flac, etc.) | Dialog with a choice: **File voice change** (one clip at a time; with several, opens the first), **Import local audio** (multi-select, imported into "Voice → Local audio") or **Add to sound pack** (added to the "My sounds" group) |
| Other | Shows that the file is not recognized |

> QQ / WeChat SILK voice messages cannot be decoded by the system; after choosing "File voice change" or "Import local audio" you are prompted to convert them to mp3 / wav first.

---

## Transmit

Location: bottom bar **Transmit**. Send sound between a phone and a computer (MicMask Desktop or the MicYou desktop client), or between two phones. From top to bottom the page has: **Send**, **Receive**, Advanced (including "Voice change for the other side"), and Remote connection.

> Since 2.1.1-alpha.25, the Transmit page is back to the two cards "Send" and "Receive", and **both can be on at the same time** (the alpha.19–24 "pick one of four modes" has been removed). Old settings are converted automatically on upgrade: Send voice change → Send; Receive injection → Receive; Ask the other side to change voice for you → Send + Receive; Voice change for the other side → only "Voice change for the other side" under Advanced is turned on.

### Send, Receive, Voice Change for the Other Side

- **Send**: tap a device in the Send card (or scan a code / enter the address manually) to start sending. **What is sent is chosen automatically**:
  1. If Receive is injecting → send the **real microphone** (obtained through the injection service, so received sound is never sent back and no loop is formed);
  2. Otherwise, if this device is currently changing voice → send the **voice-changed sound** (the other side hears the voice change result);
  3. If neither → the app records the **raw microphone** itself.
- **Receive**: after turning the switch on, this device starts listening, and the card shows the pairing code, QR code and local address. Received sound **replaces the microphone and is fed into the target app on this device** (requires Shizuku / ROOT / system privilege mode; Basic mode can only use the speaker). While this device is changing voice, received sound is played through the speaker instead, and switches back to injection automatically once local voice change stops.
- **Voice change for the other side** (under "Advanced"): this device acts as an inference node; when a connected device (another phone or a computer) asks, it changes voice for it using the current timbre and sends the result back over the same connection. **It only changes voice for the other side and does not inject the other side's sound into this device**; to inject received sound here, turn on "Receive" separately. Running it together with local voice change competes for compute; the page warns about this but does not forbid it.
- **Automatically ask the other side to change voice** (under "Advanced", on by default): while "Receive" is on here, connecting to a device with "Voice change for the other side" on automatically asks it to change voice for you — this device sends the raw sound, the other side changes voice and sends it back, and this device injects it into the target app. If the other side turns off "Voice change for the other side", is busy, or inference fails, it falls back to ordinary sending and explains this on the Send card. Turn it off if you do not want this.

**Connection method (general)**: connect both devices to the same Wi-Fi (5 GHz recommended) or turn on a hotspot on one of them. The device being connected opens "Receive" (or "Voice change for the other side") and a QR code and pairing code appear on the page; the connecting device taps it in the device list on the Send card (entering the pairing code if it is missing) or taps "Scan code". Devices connected once are remembered and reconnect automatically the next time the app opens ("Receive" is also restored automatically). When not on the same network, use [Remote connection](#remote-connection-collapsed-by-default) below.

**When the device is not found / when a computer connects to this phone's hotspot** (since 2.1.4-alpha.7): while "Receive" is on, this device announces itself on the LAN (mDNS). The system broadcast service occasionally hangs without responding, and the app retries automatically twice; if that still fails, the Receive card shows "LAN broadcast did not take effect; on the computer you can scan the QR code or enter this device's IP manually". When this phone has a hotspot on and the computer is connected to it, broadcast is often unstable, and the card gives the same advice. In that case just scan this phone's QR code in the desktop app, paste the link, or enter the local address shown on the card manually; once connected, the desktop app also probes the last address directly on later scans.

**USB to a computer**: after adb is installed on the computer and USB debugging is enabled on the phone, tap "One-tap USB connection" in MicMask Desktop (or keep "USB auto-connect" on; you can also run `adb reverse tcp:47310 tcp:47310` yourself). Then enter **127.0.0.1** manually in "Send" on the phone (use the pairing code shown on the computer). Over USB there is only this one connection, and **both directions use it**:

- Phone → computer: just connect "Send" on the phone to 127.0.0.1.
- Computer → phone: the USB mapping occupies the phone's receive port 47310, so "Receive" on the phone no longer listens on its own, and the card shows "USB mapping occupies port 47310: please connect to 127.0.0.1 in Send…". Keep "Receive" on and "Send" connected to 127.0.0.1 on the phone, then tap send to this phone in the desktop app; the computer's sound comes back to the phone over the same connection and is injected (as with simultaneous send/receive, the phone sends the real mic at this point, so there is no loop).
- After unplugging the USB cable, "Receive" on the phone switches back to ordinary listening within a few seconds, and the Wi‑Fi connection keeps working as usual.

> In older versions, "Receive" on the phone kept showing "Port 47310 is occupied" and retried every 5 seconds while USB was connected; that was the reason. When the port really is occupied by another program, automatic retries slow down gradually (5, 10, 30, 60 seconds) and stop after 10 attempts; turn "Receive" off and on again to retry.

### Which Stream the Monitoring Feed Carries

The Transmit monitoring feed (Advanced → Transmit monitoring) plays **the stream that is finally fed into the target app**; please wear headphones:

- **While receiving and injecting**: it plays the received, injected sound. For example, if a voice change program on the computer processes the sound and sends it back to the phone, the monitoring feed plays the computer's voice-changed sound, not the phone's own.
- **Sending only, while this device is changing voice**: it plays this device's voice change result (the injection service's monitoring feed).
- **Sending only, while this device is not changing voice**: the other side is asked to send back the sound it received (low bitrate); if the other side is an older version or does not send it back, the local original sound can be played (labeled "Original").
- **When asking the other side to change voice**: it plays the voice-changed sound sent back by the other side.

If the monitoring feed is too quiet, raise **Monitoring volume** under "Transmit monitoring" to +6 / +12 / +18 dB (soft limiting is applied automatically after boosting). It only changes what you hear in the monitoring feed; it does not affect the sound fed into the target app or sent to the other side. If the other side is loud but it is quiet here, export the logs and look at the "Level" in the "Transmit: receive ←" line: if voiced segments are below −30 dBFS, the sound coming from the other side is already quiet, and you should check the other side's software output or capture device volume.

### 8 Setups (Two Devices × Which One Has the Microphone)

First decide **who is speaking (which device has the microphone)**, **who changes voice**, and **which app on which device the sound finally goes into**, then set up according to the table below. "Injection" always requires Shizuku / ROOT / system privilege mode (or the MicMask module) on that phone.

| # | Two devices | Microphone on | Who changes voice | A settings | B settings | Sound finally goes into |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | Phone A → Phone B | A | A (MicMask) | Start voice change on the Voice page; tap B in Transmit "Send" | "Receive" | Target app on B |
| 2 | Phone A ↔ Phone B | B | A (MicMask) | Advanced "Voice change for the other side" | "Receive" + "Send" to A (ask the other side automatically) | Target app on B |
| 3 | Phone A → Computer B | Phone | Phone (MicMask) | Start voice change; "Send" to the computer | Desktop "Receive", "Play to" CABLE Input | Software on the computer that uses "CABLE Output" as its microphone |
| 4 | Phone A ↔ Computer B | Computer | Phone (MicMask) | Advanced "Voice change for the other side" | Desktop "Ask the phone to change voice for me" + connect to the phone; "Receive" plays to CABLE Input | Software on the computer using "CABLE Output" |
| 5 | Computer A → Phone B | Computer | Voice change software on the computer (RVC etc.) | Desktop "Send", "Input channel" = output of the voice change software | "Receive" | Target app on Phone B |
| 6 | Computer A ↔ Phone B | Phone | Voice change software on the computer | Desktop "Receive" (play to = software input) + "Send" (input channel = software output) | "Send" to the computer + "Receive" | Target app on Phone B |
| 7 | Computer A → Computer B | A | Software on A (optional) | Desktop "Send", input channel = microphone or software output | Desktop "Receive", play to CABLE Input | Software on B using "CABLE Output" |
| 8 | Computer A ↔ Computer B | B | Software on A | Desktop "Receive" (play to = software input) + "Send" (input channel = software output) to B | Desktop "Send" to A + "Receive" playing to CABLE Input | Software on B using "CABLE Output" |

Item by item:

1. **Phone A → Phone B, A speaks, A changes voice, B injects**: A starts voice change on the Voice page and taps B in Transmit "Send"; B turns on "Receive". A sends the voice-changed sound, and B feeds it into its own WeChat / QQ / game / recorder. Monitoring: A hears local voice change; B does not need monitoring (the sound is not B's).
2. **Phone A ↔ Phone B, B speaks, A changes voice for B, B injects** (when B is too slow): A turns on "Voice change for the other side" under "Advanced" (A picks the timbre and can run AI voice change); B turns on "Receive" and then taps A in "Send". With B's "Automatically ask the other side to change voice" on, B automatically asks A: B sends the raw sound → A changes voice → sends back to B → B injects it into the target app. B's monitoring feed plays the voice-changed sound sent back by A. A only changes voice and does not inject B's sound into A itself.
3. **Phone A → Computer B, phone speaks, phone changes voice** (the phone acts as the computer's voice-changing microphone): start voice change on the phone and tap the computer in "Send"; in the desktop app turn on "Receive" and set "Play to" to **CABLE Input** (VB-CABLE, installable with one tap in the desktop app). Chat / game / recording software on the computer selects **CABLE Output** as its microphone.
4. **Phone A ↔ Computer B, computer speaks, phone changes voice for the computer**: turn on "Voice change for the other side" under "Advanced" on the phone; in the desktop app turn on "**Ask the phone to change voice for me**", set "Input channel" to the computer microphone, and connect to the phone (the phone must have "Voice change for the other side" on; the list marks it as "Can change voice for the other side"). The computer sends raw sound → the phone changes voice → sends it back, played to the device in "Play to" (choose CABLE Input), and software on the computer selects CABLE Output as its microphone. The computer's monitoring feed plays the voice-changed sound sent back by the phone.
5. **Computer A → Phone B, computer speaks, voice change software on the computer changes voice, phone injects**: MicMask Desktop **does not change voice itself**; voice change is left to software you install such as RVC or w-okada. Set the software's input to the computer microphone and its output to a virtual cable (or any speaker); set "Input channel" in the desktop "Send" to that virtual cable (or "App: software name" to capture sound per process). Turn on "Receive" on the phone, and the sound is injected into the target app on the phone (requires Shizuku / ROOT / system privilege / module). This suits cases such as the system recorder on vivo / iQOO where opening the phone microphone gets muted by the system — in that case do **not** turn on "Send" on the phone (turning it on uses the phone microphone).
6. **Computer A ↔ Phone B, phone speaks, voice change software on the computer changes voice, phone injects** (the alpha.17 two-way setup): turn on "Receive" on the phone, then tap the computer in "Send" (the phone sends the raw microphone). In the desktop app turn on both "Receive" and "Send" and wire (patch) them like this: **desktop "Play to" = input of the voice change software** (for example play to CABLE Input while the software input is CABLE Output), and **output of the voice change software = desktop "Input channel"** (another virtual cable, or "App: software name"). Phone raw sound → computer software changes voice → sent back to the phone → the phone injects it into the target app. The phone's monitoring feed plays the computer's voice-changed sound. Do **not** start voice change on the phone itself (otherwise received sound switches to the speaker). The desktop "Sound device reference diagram" helps you see how these two cables should be connected.
7. **Computer A → Computer B, A speaks**: install MicMask Desktop on both. A "Send" connects to B, with "Input channel" set to the microphone (or the output of voice change software on A); B "Receive" with "Play to" CABLE Input, and software on B selects CABLE Output as its microphone. Between desktop apps MicMask only bridges; processing is left to your own software.
8. **Computer A ↔ Computer B, B speaks, software on A processes**: B "Send" connects to A (input channel = B's microphone), and B "Receive" plays to CABLE Input at the same time; A "Receive" plays to the input of the voice change software, A "Send" connects to B with input channel = output of the voice change software. Software on B selects CABLE Output as its microphone.

> Tip: when Send and Receive are both on and the other side is using its speaker, the other side may hear an echo, so wear headphones; a phone that sends and receives at the same time opens its own microphone, and some apps may be muted by the system (see the vivo / iQOO section below).

### Advanced (Collapsed by Default)

Tap "Advanced Expand ▾"; the items are, in order:

1. **Auto-connect** (on by default): restores Receive and reconnects to paired devices when the app opens, and reconnects automatically after a disconnect. After you manually tap "Stop sending", sending is not resumed automatically until you connect manually again.
2. **Device name**: the name the other side sees when searching and connecting on the LAN.
3. **Transfer protocol**: MicMask native (encrypted, recommended) or MicYou compatible (plaintext, PCM only). Cannot be switched while sending or receiving is in progress.
4. **Encoding preference**: Opus (saves data, tolerates packet loss) or PCM (USB / direct hotspot). The receiver's preference wins: while this device is receiving, the other side encodes according to the setting here; while this device is sending, it sends according to the receiver's setting and ignores this one. When a phone sends to the desktop app, the desktop's "Receive encoding (phone → computer)" is used (Opus by default); if you want PCM, change it in the desktop app (in currently released desktop versions, turn Receive off before changing it). To see the encoding actually used, check the send status line and the log line "Transmit: send encoding → … using X according to the other side's receive preference". Since 2.1.4-alpha.6 it can also be changed while sending or receiving: the change is announced to connected devices immediately, and the other side (phones / desktop versions 2.1.1-alpha.13 and later) switches to the new encoding for this device right away without disconnecting; older peers still follow their own settings.
5. **Transmit monitoring**: see "Which stream the monitoring feed carries" above; please wear headphones.
6. **Stereo sending** (MicMask native protocol only, off by default): sends in two channels only when the app is sending the raw microphone it recorded itself (no voice change on, no asking the other side to change voice) and the other side supports receiving stereo (newer desktop versions, not yet released), which suits recording music or ambient sound. If the other side is an older desktop version or a phone, it is sent as mono automatically without error. Many phone microphones are mono themselves, so turning it on may not audibly produce stereo; with PCM encoding stereo data is larger and switches to TCP.
7. **Performance floating window**: a small capsule at the top of the screen showing end-to-end latency, jitter / buffer, packet loss, bitrate, the other side's inference time and CPU; single tap to switch between full and compact, long-press and drag to move. The first time you open it you must allow "Display over other apps".
8. **No encryption inside tunnels**: applies only to connections through VPN tunnels such as Tailscale / WireGuard / ZeroTier / EasyTier, and takes effect only when both sides turn it on; LAN and direct public-network connections are always encrypted.
9. **Allow paired devices to switch this device's timbre** (MicMask native protocol only, off by default): when on, a computer connected with the pairing code can view this device's timbre list and switch the current timbre (requires a desktop version that supports this feature, not yet released). It only takes effect on encrypted connections ("No encryption inside tunnels" only relaxes audio; control messages like these are still encrypted); every time the timbre is switched, the phone shows a prompt "'Computer name' switched the timbre to X"; switching too fast in a row (within 1.5 seconds) is rejected. While this device is doing AI voice change it is a hot switch with no stream interruption; while this device is doing "Voice change for the other side", changing the timbre reloads the model and there is no sound for a few seconds. While it is off, the computer cannot see this device's timbre names and all requests are rejected. Turning it on or off notifies connected devices immediately.
10. **Voice change for the other side** (MicMask native protocol only): see above. When on, three pre-inference options appear below: denoise the other side's raw sound, skip inference when the other side is silent, and use the other side's voiceprint to filter out other people.
11. **Automatically ask the other side to change voice** (MicMask native protocol only, on by default): see above.

When sending, you may see "**The computer is fully connected and is not receiving this phone**" (since 2.1.4-alpha.6): the desktop app has "Receive from multiple phones at once" on and is already at its limit, so this phone will not reconnect automatically; raise the limit on the computer or disconnect another phone first. Older phones show "The other side has stopped receiving" in the same situation.

Finally there is "Usage instructions", covering connection methods for the desktop app, USB and across networks.

### Remote Connection (Collapsed by Default)

At the very bottom of the Transmit page. Used when the two devices are not on the same network: turn it on, follow the prompts to download the plugin and sign in to the same Tailscale account, then pick the other side from the list. The node runs inside the app process, so remote connections drop when the app is frozen or closed by the system. When networking with EasyTier, ZeroTier or WireGuard, enter the other side's address labeled VPN manually; since desktop version 0.1.0-alpha.6 these virtual adapters are also recognized by their display names ("No encryption inside tunnels" then applies accordingly).

### The vivo / iQOO System Recorder

On some vivo / iQOO models, whenever MicMask is using the phone microphone, the system recorder is muted by the system, and no change of recording method lifts it; the status line suggests using Transmit instead. In that case follow [setup 5](#8-setups-two-devices--which-one-has-the-microphone): change voice with voice change software on the computer, have MicMask Desktop send to the phone, and turn on only "Receive" on the phone, not "Send" (when the phone does not open its own microphone, the system recorder can record normally).

---

## Using in QQ / WeChat / Games

Using Shizuku mode as an example:

1. Make sure Shizuku is running, that MicMask's running mode is "Shizuku mode" and shows "Authorized" (or use ROOT mode / system privilege mode).
2. Keep the scope on "Auto detect"; or choose "Manual selection" and check QQ / WeChat / games under "Target apps".
3. Pick a timbre in MicMask and tap "Start". It is recommended to also turn on the floating window so you can switch and stop from other apps.
4. Switch to QQ / WeChat / the game and start a voice call, send a voice message or open in-game voice as usual. The other party hears the voice-changed sound.
5. To hear your own voice change, wear headphones and turn on "Real-time monitoring".
6. When done, tap "Stop" in the floating window or the app. If an app has no sound after stopping, see [FAQ](#faq-and-troubleshooting).

Tips:

- If latency feels high in a game or call, try the "Standard 0.3s" tier in the AI advanced parameters (provided the phone can keep up).
- If the other party says the sound is too quiet or distorted, adjust it with "Volume gain".
- If the sound feels muffled, try turning off "Noise reduction mode" in Settings → Voice settings (this switches to the raw microphone).

In Basic mode: hold "Hold to record a sentence", then release to convert and play through the speaker; you need to hold the phone close to another device or use the speaker during a call, and the other party hears the original sound at the same time, so the effect is limited.

---

## How to Read the Performance Status Line

While AI real-time voice change is running, the top card shows a one-line performance summary, for example:

```text
Latency about 516 ms · real-time rate 0.55
```

| Field | Meaning |
| --- | --- |
| Latency about | Approximate time from speaking until the sound is handed to the system mixer = **block length + block ready to push + output buffer** (all three are in the expanded details). In 2.1.2-alpha.6 and earlier, after the mic opened, "pending playback to mixer" was used instead of the output buffer, so block length and processing time were counted twice and the value showed several hundred milliseconds too high, returning to normal only after a hot timbre switch; actual audio latency is unaffected. Does not include the other app's own processing (QQ / WeChat etc.) or network time |
| Real-time rate | **Stage load ÷ block length**, i.e. "× block length" in the details. **Approaching 1 means audio dropouts**; when it exceeds 0.9 a ⚠ appears at the end of the line |

For the example above: block length 300 ms + block ready to push 96 ms + output buffer 120 ms ≈ 516 ms; stage load 166 ms ÷ 300 ms ≈ 0.55.

Tap the status line to expand the details:

- **Pending playback to mixer X ms · stage load Y ms (R × block length)**: pending playback = the length of audio that has finished inference and is still in the output buffer waiting for the system mixer to take it (computed from the sampling progress of this capture and the mixer); stage load = the time of the slower of feature extraction and timbre synthesis (when serial, the sum of both); R = stage load ÷ block length. When an older service does not report pending playback, this line shows "Stage load X ms · block length Y ms".
- **Features X / Y ms (median / p95)**: time for HuBERT feature extraction + pitch extraction (including retrieval). When the pitch algorithm is set to FCPE this item is usually noticeably smaller.
- **Synthesis X / Y ms (median / p95)**: time of the timbre synthesizer.
- **Block ready to push X / Y ms (median / p95) · block length Z ms**: time from a block of recording being complete until inference finishes and it is put into the output queue (previously called "end-to-end").
- **Over budget / dropped blocks / silent blocks**: number of blocks whose inference exceeded the block length, number of blocks discarded, and number of blocks skipped for being below the silence threshold. Under the 27-version scheduling, when processing cannot keep up, blocks are dropped and silence is inserted (alpha.27 behavior); under the PR #3 scheduling, "input backlog processing" is used: when the backlog exceeds the limit, pauses between sentences are compressed first, and only if it still exceeds the limit are the oldest speech segments dropped (with a very short fade-out and fade-in at the seam); dropped speech segments count toward dropped blocks: the result is that half a word occasionally goes missing, rather than gradually lagging by half a beat and finally swallowing a segment at random. Frequent dropped blocks mean this phone could not keep up at the time; switch to a power-saving tier or let the phone cool down.
- **Output buffer / dropouts / mic level / targets recording**: output queue length, dropout count, microphone level, and number of target apps that are recording.
- **Input queue / coverage by this capture**: the length of recording not yet taken by inference, and the total length overwritten by new recording when inference cannot keep up (shown only on service versions that support it).

Pending playback only goes as far as the system mixer; when the target app (QQ / WeChat etc.) actually receives the sound must be measured separately with recording on both ends.

When there is no speech it shows "Waiting for speech… · block length X ms".

How to judge:

- If the "real-time rate" (i.e. "× block length") stays above 0.9 for a long time and dropouts keep increasing → switch to the power-saving 0.5s tier, or reduce background apps and let the phone cool down; on Dimensity models you can stop voice change and run "Performance test" once.
- The "over budget" warning appears only when a single feature or synthesis stage exceeds the block length, or when block ready to push exceeds twice the block length, at most once per 5 seconds.

### Latency Too High? (One-Tap Self-Check)

AI voice change runs entirely on the phone (nothing is uploaded to the cloud) and is demanding on performance, so a flagship phone is recommended. For heavy scenarios such as large games, it is better to use [Transmit](#transmit) to hand voice change to a computer or another phone and only send/receive audio here.

Tap "Latency too high?" to the right of the status line to list common factors and check this device: chip, temperature, battery and power saving, memory, CPU, running state (tier / block length / backend / real-time rate), output device, and the latency comparison "inside MicMask / after switching to another app". Each item is marked "Normal / Notice / Big impact", followed by deduplicated suggestions with buttons for anything that can be handled in one tap (switch tier, battery optimization, power saving settings, open Transmit).

- **Low real-time rate (< 0.7) but high latency**: there is enough compute, and the latency comes from block length and buffering, so switch to a faster tier.
- **Real-time rate near or above 1, or dropped blocks recently**: the phone is at its limit, and switching to a faster tier will not help; cool it down, turn off power saving, charge it, clear background apps, switch to a lighter timbre, or use Transmit.
- **An app is frequency-limited while recording**: each time a target app stops recording, MicMask tallies the dropped blocks and big-core frequency for that stretch. If an app (for example Kuaishou direct messages with hold-to-talk) has dropped blocks ≥ 20% while recording and the big-core frequency is at half its peak or less, the status line shows "Frequency limited while X is recording", and the first self-check suggestion says the same: the system has limited CPU frequency for this app (common in HyperOS and similar per-app power policies), so voice change cannot keep up and swallows syllables. It is recommended to set the scheduling method in AI → Advanced → Experimental features → Scheduling diagnostics to "Auto" and input backlog processing to "3 blocks" (both can be changed with one tap in the self-check), turn on performance mode in system settings, and hold for another 1–2 seconds after speaking before releasing. After that app finishes recording a segment normally, the prompt disappears automatically.
- **Phone throttled from heat**: when the system thermal state reaches "moderate" or above, the thermal margin approaches its limit, or the CPU temperature is very high during voice change (about 95 °C or above), the first suggestion says "Phone throttled from heat": cool the phone down first (take off the case, do not play while charging), close unused background apps, and then check latency again.
- **Chip**: measured Snapdragon 8 Gen 3 and above, and Dimensity 9400 and above (with NPU on) can keep the status line latency within 1000 ms (about 610–690 ms); lower-tier Snapdragon, Dimensity and other processors may be higher — on Dimensity models turn on NPU first under "Advanced → Inference backend" and see, and the most effective option is a more powerful phone.
- **Slower after switching to a game or another app**: the system lowers MicMask's priority, and games also compete for CPU / GPU. Lock MicMask in recents, turn off battery optimization, keep the floating window on, and lower the game's graphics quality and frame rate.

At the bottom of the dialog, "Still feels high": latency only affects how speech connects, not the sound quality the other party hears, so for gaming and voice chat it mostly does not matter. After confirming, the status line switches to showing "Smooth / Slow" (Smooth when the real-time rate is < 0.85 and there were no dropped blocks in the last 30 seconds); long-press to see the numbers temporarily; you can restore the numbers under AI "Advanced → Performance and latency → Show latency values". Logs still record the numbers as usual, and exporting logs attaches the most recent self-check result.

---

## FAQ and troubleshooting

### An app has no sound after stopping voice changing

Tap **Settings → Other → Audio restore** ("tap here to restore when an app has no sound"). It stops injection, restores the real microphone, and changes the `PLAY_AUDIO` permission that was set to denied back to allowed.

> When the log shows "`PLAY_AUDIO` was set to denied", it means an app's playback permission was disabled by the system or another tool (**not written by MicMask**); use "Audio restore" to bring it back with one tap.

### The other side cannot hear me after voice changing starts, or hears the original voice

- Confirm that the runtime mode is Shizuku mode and that it is authorized, and that Shizuku is still running (after rebooting the phone you need to start Shizuku again).
- If "In-process audio feed (module)" is on, tap "Restart all" in "In-process audio feed target apps", or force stop the target app in the system settings and open it again.
- The system recorder on vivo / iQOO cannot record the changed voice: see [audio relay](#the-vivo--iqoo-system-recorder).
- When the scope is set to "Manual selection", confirm that the target app is ticked.
- Start voice changing first, then start the call in the target app; if you are already in a call, hang up and dial again.
- When the status line shows a microphone hint (no microphone data received, pure silence, muted by the system), try turning on "Compatible recording".
- If the input microphone is set to "Bluetooth headset", some phone and headset combinations record no sound (the system does not establish a Bluetooth call link). MicMask retries once automatically first, and if there is still no sound it uses the phone microphone for this session and shows "The Bluetooth headset microphone has no sound… switched to the phone microphone" in the status line; in this case, change the input microphone back to "Auto".
- If voice changing continues after you leave the app, or will not stop, tap **Settings → Other → Stop injection**.
- If an app keeps saying "muted by the system" or "please use audio relay", or the call microphone never works with the call recording method, although you have already changed headsets and upgraded the system: tap **Settings → Other → Reset source switching**, and the decision is made again the next time voice changing starts.
- Some phone models have systems that do not support injection; you can export logs and report. When "This phone cannot use Shizuku injection" appears as soon as you tap start, see [the next section](#tapping-start-says-the-system-does-not-allow-shizuku--adb-microphone-injection).
- If every time you tap start it reports "Failed to deliver model: call failed" or "Injection service disconnected", or shows "The current Shizuku is not the official version": see [this section](#it-says-the-current-shizuku-is-not-the-official-version).

### Tapping start says "The system does not allow Shizuku / adb microphone injection"

The log says "Real-time voice changing failed to start: the shell of the current ROM does not have the MODIFY_AUDIO_ROUTING permission". The system on this phone does not give the shell (services started by Shizuku or adb run with the shell identity) audio routing permission, so MicMask cannot feed the changed voice into other apps' microphones. This is a limitation of the system (ROM), and **tapping start repeatedly or restarting Shizuku will not help** (seen on some Huawei Android 12 and some Xiaomi Android 11 phones).

- **Phone already rooted**: flash the [MicMask module](#micmask-module-optional-on-rooted-devices) and reboot, then turn on "System permission mode" in **Settings → Runtime mode**. Turning on "ROOT mode" alone usually does not work either: ROOT mode also drops to the shell identity when it launches the injection service.
- **No ROOT**: you can only use [Normal mode](#normal-mode-no-authorization-needed) (playback through the speaker, the other side may hear your original voice), or [audio relay](#transmit) to have a computer / another phone change the voice and send it over (the receiving side also needs to be able to inject).

The first time MicMask hits this error it shows an explanation and remembers the result per "this phone + current runtime mode + current app version": afterwards, tapping start in the same mode shows the explanation directly and no longer launches injection. Switching the runtime mode, toggling "In-process audio feed (module)", upgrading the app, or a system upgrade triggers a new check automatically; you can also tap **Settings → Other → Reset source switching** to clear this record manually.

### It says "The current Shizuku is not the official version"

In the log the injection service connects ("Injection service connected: uid=2000") and disconnects a few tens of milliseconds later; the "tail of the injection process stdout/stderr" contains `ClassNotFoundException: moe.shizuku.api.BinderContainer`, or the word `shizukucompat` appears; the UI shows "Failed to deliver model: call failed", and tapping start over and over gives the same result.

Cause: this phone has a **third-party Shizuku-compatible build** installed, not the official Shizuku from RikkaApps. The compatible build has a defect in the code that starts the injection process: after handing over the injection service it fails while reading data itself, then makes the whole process exit, and the injection process disappears with it. This is not a problem with MicMask or the phone system, and restarting Shizuku or reinstalling MicMask will not help.

The first time MicMask detects this, it says "A third-party Shizuku-compatible build was detected: the injection process will now be started by MicMask itself, please tap start again", and from then on it starts the injection process itself (bypassing the compatible build's startup code). If that works, it keeps starting this way in Shizuku mode. If self-starting does not work either, it shows "The current Shizuku is not the official version" and remembers the result per "this phone + runtime mode + app version + Shizuku": afterwards, tapping start shows the explanation directly and no longer launches injection.

How to fix:

1. Uninstall the third-party Shizuku-compatible build.
2. Install the official Shizuku: made by RikkaApps, download it from [GitHub](https://github.com/RikkaApps/Shizuku/releases) or Google Play (you can also get there from the [Shizuku website](https://shizuku.rikka.app/)), and start it by following the steps in [Shizuku mode](#shizuku-mode-recommended).
3. Go back to MicMask and authorize Shizuku again. After switching to the official build, re-authorizing, switching the runtime mode, or upgrading the app clears the record above automatically; you can also tap **Settings → Other → Reset source switching** to clear it manually.

### It says "The app external data directory is not writable" / importing a voice fails

When you open the app it says "The app external data directory (Android/data/com.taocrypt.micmask) is not writable", or importing a .pth voice, a QQ recording to send, TTS, etc. reports "Access denied": the directory still exists, but it no longer belongs to MicMask (common after clearing data, reinstalling, or writing to it with root / adb), so the app cannot write to it.

- Delete the whole `Android/data/com.taocrypt.micmask` directory with a file manager (or root), then restart MicMask and the system recreates it. Recordings, outputs, and models stored outside will be deleted with it, so copy them out first if you need them.
- From 2.1.4-alpha.4, importing a .pth voice no longer fails because of this: models are installed in the app's internal directory, and old external files that cannot be deleted are ignored. This message appears only once.

### Howling and echo

- When playing through the speaker, the speaker sound is picked up by the microphone again, which causes howling. **Please wear headphones**, or turn off "Real-time monitoring". Without headphones, turning on "Real-time monitoring" asks for confirmation first (in the floating window, tap again within 4 seconds).
- Turning on "Noise reduction mode" (echo cancellation) reduces echo.
- **The other side's voice gets voice-changed and sent back, and gets sharper and sharper** (both people on speaker with the microphone open at the same time, for example free mic in a QQ voice room): on speaker, the other side's voice is picked up by the microphone, voice-changed, and sent back, forming an echo; each round shifts the pitch again, so it gets sharper and sharper. When MicMask detects "speaker output + the target app is recording continuously + another app is playing", it shows a hint once (with an optional "Do not show again"). How to fix:
  - **Wear headphones** (wired or Bluetooth both work). As long as one side wears them, the sharper-and-sharper loop is broken; it is best if both people do.
  - Turn off "Real-time monitoring" when on speaker.
  - Raise the silence threshold (for example -45 dB; if the echo is still obvious, go toward -40 dB, and if words start getting swallowed, move it back); lower the target app's volume, and do not put the phone on the desk facing the microphone.
  - Record a voiceprint for the **voiceprint threshold** and turn it on; voices that do not sound like you are turned down. If you use voiceprint focus but the phone cannot handle it (the log says "nearby human voice"), on speaker it automatically switches to the recorded voiceprint threshold.
  - The "Echo cancellation" switch only cancels the echo of monitoring / recording preview; it **cannot cancel the other side's voice played out by apps such as QQ**.
- When on speaker, automatic gain is at most +6 dB (headphones are still +30 dB), to avoid amplifying the echo as well; if your own voice becomes too quiet on speaker and is treated as silence, lower the silence threshold a little.

### The other side hears the original voice in Normal mode (playback leak)

Normal mode can only play the changed voice out of the speaker; the target app's microphone still records your original voice. This is an inherent limitation of Normal mode; to replace the original voice completely, use Shizuku mode.

### Audio dropouts, stutter, and rising latency

- Check the "real-time factor" in the status line; if it is close to 1, use the 0.5s power-saving tier, or leave it on "Auto" so it steps down automatically.
- Use the default thread count first. On Dimensity phones you can stop voice changing and then use "Performance test" to compare scheduling methods with the current voice, and check the continuous-output and backlog results.
- When the phone gets hot the CPU throttles; you can take off the case and lower the screen brightness.
- When MicMask goes to the background, some systems throttle it, synthesis takes noticeably longer, and automatic step-down may be triggered.
- Tap "Latency too high?" in the status line to run a self-check; see [Latency too high? (one-tap self-check)](#latency-too-high-one-tap-self-check).

### Voice changing stops after running in the background for a while

- In 2.1.1-alpha.19–alpha.21 on phones such as vivo and Xiaomi, voice changing stopped by itself about 20 seconds after switching to another app; this is a fixed issue, so upgrade to alpha.22 or later. From alpha.23, phones where the MicMask process is not visible (such as some OPPO phones) also no longer drop voice changing because the app has not responded for a long time.
- Some systems (ROMs) reclaim background apps. In the system settings, allow auto-start / associated start for **both MicMask and Shizuku**, set battery optimization to "Unrestricted", and lock MicMask in the recent tasks; on vivo, also turn on "High background power usage".
- **Settings → Other → Battery whitelist** adds it with one tap (it only affects the app process, that is the UI, the floating window, and audio relay; it does not affect the voice changing inference inside the injection process).

### The first word gets cut off

- Lower "Silence threshold" in the advanced parameters (the default is -60; you can go down to -65 to -70).
- As soon as a third-party app (WeChat, QQ, etc.) opens the microphone, MicMask's recording may be muted by the system (concurrent recording limit). From 2.1.4-alpha.2, when this happens it takes over again immediately and no longer waits 2 seconds; when the microphone opens it also trims more of the muted backlog from before the press, so the first sentence gets in earlier. If the start is still swallowed, export logs and report (search the log for "target mic on").
- On Snapdragon phones, if the first sentence after a period of silence is swallowed, you can try "Advanced → Experimental features → First-sentence buffer protection (experimental)"; the delay at the start increases slightly (at most about one block length). See [Advanced parameters](#advanced-parameters).
- If the input channel is a Bluetooth headset and "Acquire on demand" is on, the first 0.5–1.5 seconds or so are the phone microphone's sound; see [Other switches in voice changing settings](#other-switches-in-voice-changer-settings).

### Importing .pth fails

- Make sure it is an RVC v1 / v2 model with pitch (f0), with a sample rate of 32k / 40k / 48k.
- Old `.pth` files need to be re-saved on a computer with a newer version of PyTorch.
- The error message appears in the import result prompt and is also written to the log.

### Slow or interrupted downloads

Usually this is a network problem, not the app. When a download stays very slow (average below 100 KB/s over 15 consecutive seconds) or the network drops, the app shows an explanation once (only once per download). You can:

1. Switch to an alternate repository: add or switch it in "Settings → Model repository"; the address is available in the QQ group or the Tencent Channel.
2. Change networks, for example switch to mobile data (many users report it gets faster).
3. Go to the official [resources page](https://micmask.taocrypt.com/resources/) and download with Quark / Xunlei cloud drive, then import back in the app. "Open resources page" in the download prompt goes straight to the matching resource for that download entry (the page scrolls to and highlights that card):
   - AI voice changing / File voice changing (both share the same): the base models (hubert_dyn8.onnx, rmvpe_q8.onnx, and the FCPE pitch model fcpe_q8.onnx) are in "[RVC base models](https://micmask.taocrypt.com/resources/#rvc-base)", and voices are in "[RVC voice models](https://micmask.taocrypt.com/resources/#rvc-voice)"; after downloading, tap "Import model" in **Voice changing → AI voice changing**;
   - MeanVC2: the real-time set and the speaker encoder are in "[MeanVC2 base models](https://micmask.taocrypt.com/resources/#meanvc2-base)", and extracted voiceprint voices are in "[MeanVC2 voice models](https://micmask.taocrypt.com/resources/#meanvc2-voice)";
   - Text to speech (GPT-SoVITS): "[GPT-SoVITS base models](https://micmask.taocrypt.com/resources/#gptsovits-base)" and "[GPT-SoVITS voice models](https://micmask.taocrypt.com/resources/#gptsovits-voice)"; after downloading, tap "Import from phone" on the text to speech page;
   - After downloading the "[sound packs](https://micmask.taocrypt.com/resources/#soundpack)", tap "Import sound pack" on the **Voice** page.

### Stuck at boot / endless reboots, the module disabled itself

After installing the MicMask module (from build 4, the module zip of 2.1.4-alpha.5):

- **Usually you do not need to do anything**: if the last boot did not finish, the next boot turns off "System permission" and "In-process audio feed" automatically; if it still cannot boot, the boot after that disables the module entirely. When system processes keep restarting and the phone is stuck on the boot screen, the module reboots the phone once on its own; if it is completely frozen, hold the power button (or power + volume up) to force a reboot.
- After booting, open MicMask and you will see "The last boot was abnormal, the module was automatically downgraded". Tap "**Export logs and report**" first (the export package includes `module-diag/`: stage records of the last 4 boots and incident snapshots, plus full diagnostics and the boot logs of KernelSU / APatch themselves when ROOT is available), then restore one item at a time. You can also choose "Keep off" and restore later in "Settings → Runtime mode → Module self-rescue".
- If it still cannot boot after the automatic back-off, the cause is most likely not MicMask (for example a Zygisk implementation conflict, or another module). Enter the manager's safe mode: while the manufacturer logo is shown at boot, keep holding "Volume down" until the system starts (Magisk, KernelSU, and APatch all disable every module; Magisk also turns off Zygisk), then delete or disable the MicMask module in the manager.
- If after rebooting you land in recovery and it says "Cannot load the Android system / Factory reset", **choose "Retry / Reboot", not factory reset**.
- When reporting, state the phone model, system version, Android version, manager and its version, which Zygisk you use (Magisk built-in / Zygisk Next / ReZygisk / NeoZygisk), which other modules are installed, and which apps are ticked for in-process audio feed.

### Known limitations

- Only arm64 phones are supported; real-time AI voice changing is CPU-intensive, so mid-range and low-end phones may only manage the power-saving tier.
- Quantized models lose some audio quality compared with the desktop version.
- The audio policy of some phone models or system versions does not support injection, so real-time voice changing is unavailable (you can use Normal mode; with ROOT you can try the MicMask module's System permission mode).
- On some vivo / iQOO phone models the system recorder is muted by the system while MicMask has the microphone open, so only audio relay works (voice changing software on a computer changes the voice, the desktop version sends it, and the phone only receives).
- Speaker output howls easily; please wear headphones.
- Shizuku started via wireless debugging needs to be started again after rebooting the phone.
- Early beta versions (before 2.0-alpha7) used an old package name and are not the same app as today's `com.taocrypt.micmask`; they cannot be upgraded over, so uninstall the old version and install again. The old version's data is not kept.

---

## Exporting logs and reporting

When you run into a problem, logs help locate it quickly.

1. After reproducing the problem, open **Settings → Other → Logs**.
2. You can filter by level (Error / Warning / Info / Debug / Metrics), search, and pause.
3. Tap "Export", fill in the **title** (used as the file name; when an issue type is selected, "[type]" is prefixed to the file name) and **the specific problem you ran into** (describe the situation or the reproduction steps as fully as you can: what you did, what happened, and when it started; at least 20 characters excluding punctuation and spaces, and padding with repeated characters or sentences does not count). It is recommended to also fill in the optional **QQ number** (5–12 digits) so you can be contacted, otherwise the report may be ignored; it is written to report.txt in the export package. Then save it to `Download/MicMask` and share it directly; or tap "Share" to send the log text currently shown. With Shizuku / ROOT, logcat.txt in the export package includes filtered system logs (crash, module, audio, and Bluetooth related) and contains no recordings.
   The top of the export dialog lets you choose an **issue type** (High latency / Slow or interrupted download / Audio dropouts and stutter / The other side cannot hear me / Other), which is written to the log and report.txt. If you choose "High latency" you can run a [latency self-check](#latency-too-high-one-tap-self-check) first, and the result is attached to the log automatically; if you choose "Slow or interrupted download", the [network explanation](#slow-or-interrupted-downloads) is shown first, and you can still continue exporting after reading it.
4. Without Shizuku, or if you suspect a system compatibility problem, tap "Self-check", copy the adb self-check command, run it on a computer, and send the output to the developer together with the log.
5. For stutter problems you can send the log together with the [lag analysis prompt](https://github.com/danzfadlullah/MicMask-Plus/blob/main/docs/lag-prompt.md) to an AI such as Doubao for a first check.

Feedback channels (**Settings → Other → About MicMask → Feedback**):

- **Report a problem**: describe the problem in the app, with logs and screenshots attached if you like.
- **QQ group**: 780988679 (MicMask user group).
- **Tencent Channel**: MicMask001 (the only MicMask channel, [channel share page](https://pd.qq.com/qqweb/qunpro/share?_wv=3&_wwv=128&appChannel=share&attaContentID=52e2f61d5f1b4354a3fc33b79c39a447&biz=ka&businessType=9&from=246610&inviteCode=2ShAXwM1bvp&mainSourceId=share&subSourceId=others)); if the QQ group is full you can join the channel. Tapping "Join channel" opens QQ directly first, and falls back to opening the channel web page in a browser if QQ is not installed or cannot be opened.
- **GitHub Issues**: <https://github.com/danzfadlullah/MicMask-Plus/issues>; please put the phone model and chip in the title.

When reporting, please state as much as possible: phone model, Android version, MicMask version, runtime mode, the voice and tier you use, and the steps that led to the problem.

---

## Support and donations

MicMask is completely free and open source. If it has helped you, you are welcome to support the author on [Afdian](https://afdian.com/a/taocrypt).

- Go to **Settings → Other → About MicMask → Support development → Donations** to open Afdian; it links this device automatically, and all promotions in the app are turned off while the sponsorship lasts.
- After paying on the web, changing phones, or reinstalling, you can link by order number (each sponsor can link up to 3 devices).
- Sponsors appear on the app's supporters wall.

---

## Disclaimer and model licensing

> The following is a usage reminder and **does not constitute legal advice**. Consult a professional if you have questions.

- This project is for learning and entertainment only. **Using it to impersonate others, commit fraud, harass, or for any illegal purpose is prohibited**, and users bear full responsibility.
- MicMask ships with no voice models. The model repository and third-party models are maintained by the community and are unrelated to this project.
- **Before using someone else's voice model, you must obtain authorization from the rights holder of the voice**. Training or using a model with a real person's voice (including streamers, celebrities, and people around you) may involve portrait rights, voice rights, personality rights, and similar issues; using the voices of anime or game characters may involve the rights of voice actors and copyright holders.
- Do not use voice changing to impersonate someone's identity in conversations, transactions, or verification.
- AI-generated content that the law requires to be labeled (for example audio and video published publicly) must be labeled as required.
- All inference runs locally on the phone and recordings are never uploaded. For the data practices of anonymous statistics, announcements, and feedback, see "About → Other → Privacy notice" in the app.

---

## Open-source license

MicMask is open source under the [GPL-3.0](https://github.com/danzfadlullah/MicMask-Plus/blob/main/LICENSE) license. Declarations for upstream projects and third-party components are in [NOTICE.md](https://github.com/danzfadlullah/MicMask-Plus/blob/main/NOTICE.md) in the repository.

Source code: <https://github.com/danzfadlullah/MicMask-Plus>
