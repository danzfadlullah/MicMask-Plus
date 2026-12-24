<div align="center">

# MicMask Plus

<p align="center">
  <img src="docs/screenshots/micmask-plus-logo.png" width="180" alt="MicMask Plus logo">
</p>

Real-time RVC voice changer for Android, maintained as a personal fork of [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask) optimized for MediaTek.

<p>
  <a href="https://github.com/danzfadlullah/MicMask-Plus/releases/latest"><img src="https://img.shields.io/badge/version-1.0.2-1f6feb?style=flat-square" alt="Version 1.0.2"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20%7C%20arm64--v8a-3ddc84?style=flat-square" alt="Android 8.0+ arm64-v8a">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-555555?style=flat-square" alt="GPL-3.0 License"></a>
</p>

**English** · [Bahasa Indonesia](README.id.md) · [中文](README.zh.md)

[What changed](#what-changed-from-upstream) · [Install](#install) · [First run](#first-run-and-usage) · [Hardware & NPU](#hardware-and-npu-status) · [Build](#build) · [License](#license-and-credits)

</div>

> Personal single-maintainer fork, not a community release. Upstream fixes may lag behind here; if you want the official version, use [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask).

## What changed from upstream

| Area | MicMask Plus |
| --- | --- |
| Languages | English is the base language (`app/src/main/assets/i18n/`). Bahasa Indonesia (`id.json`) and Simplified Chinese (`zh.json`) are keyed by English, and the app follows the system language unless overridden. |
| Runtime mode | Shizuku or ROOT is required. Normal speaker-fallback mode is removed, so missing authorization prompts you directly instead of falling back. |
| Built-in model repos | First launch seeds two repos in order (`PresetRepos.kt`): upstream `cnb.build/taocrypt/MicMask`, then this fork's backup release (`models-v1`). |
| First-run wizard | Downloads missing essential models, benchmarks Latency / Balanced / Quality presets across ORT, NEON, and NPU paths, and applies the option you pick. |
| Experimental toggles | Enabling experimental or NPU options opens a warning dialog listing trade-offs, with a per-feature option not to ask again (`ExperimentalSpecs.kt`). |
| Song cover | Adds a Cover page (`CoverPage.kt`) that separates vocals on device using `Kim_Vocal_2.onnx` (UVR MDX-Net), downloaded on demand from Hugging Face with SHA-256 verification. |
| Logs | Log export writes plain-text `.log` copies next to the ZIP archive (`LogPlainExport.kt`) so you can read them without unzipping. |
| Documentation | `docs/manual.md` is translated to English and fetched from this fork. |
| Updates | Hybrid in-app updater (`Updater.kt`): Stable channel tracks versioned `v*` releases and Dev channel tracks rolling `dev-build` builds via `update.json` and `build_stamp`, with SHA-256 verification before install. |
| Tailscale plugin | Plugin releases (`ts-plugin-v0.1.0` and `ts-plugin-v0.1.1`) are mirrored to this repository with rewritten manifest URLs. |
| Identity | Display name is **MicMask Plus**. Current version is `1.0.2` (separate from upstream `2.x`), with `versionCode` `210` monotonic and package ID `com.danzfadlullah.micmask` so updates preserve app data and Shizuku authorization. |

## Install

Grab the latest stable APK from [GitHub Releases](https://github.com/danzfadlullah/MicMask-Plus/releases/latest) (or switch to the rolling [`dev-build`](https://github.com/danzfadlullah/MicMask-Plus/releases/tag/dev-build) channel inside **About → Update channel**). All CI builds are signed with the same stable keystore so updates install directly over existing builds:

- **Stable download:** [app-release.apk (v1.0.2)](https://github.com/danzfadlullah/MicMask-Plus/releases/download/v1.0.2/app-release.apk) (arm64-v8a only)
- **Rolling dev download:** [app-release.apk (dev-build)](https://github.com/danzfadlullah/MicMask-Plus/releases/download/dev-build/app-release.apk)
- **Requirements:** Android 8.0+ (`minSdk 26`; Shizuku injection needs Android 10+), arm64-v8a device, and [Shizuku](https://shizuku.rikka.app/) or ROOT.

Models are **not** bundled in the APK. Download them inside the app from the preloaded repositories, or inspect the backup files manually in [docs/models-backup.md](docs/models-backup.md).

## First run and usage

<details>
<summary>Quick start checklist (4 steps)</summary>

1. Install [app-release.apk](https://github.com/danzfadlullah/MicMask-Plus/releases/download/v1.0.2/app-release.apk) and grant microphone permission.
2. Start Shizuku (or grant ROOT) and approve MicMask Plus when prompted.
3. Let the first-run wizard fetch the essential models (`hubert_dyn8.onnx`, `rmvpe_q8.onnx`, `atri_net_g_t1024_q8.onnx`, plus the streaming synth) and run the benchmark. Pick the preset you want to apply.
4. Select a voice, set pitch shift if needed, and start voice conversion. Wear headphones to prevent speaker feedback.

For full parameters, routing options, and troubleshooting, read the [English user manual](docs/manual.md) (see [FAQ and troubleshooting](docs/manual.md#faq-and-troubleshooting)).

</details>

<details>
<summary>Backup models and song-cover model</summary>

The upstream repository (`https://cnb.build/taocrypt/MicMask`) remains the primary model source. This fork hosts two separate references:

- **Essential RVC backup (`models-v1`):** 7 files mirrored byte-for-byte with SHA-256 checksums and restore steps in [docs/models-backup.md](docs/models-backup.md).
- **Vocal separation (`Kim_Vocal_2.onnx`):** Downloaded directly by the device from `aaatmy/uvr-mdx-net-onnx` on Hugging Face (`CoverModel.kt`) and checked against its expected size (`66759214` bytes) and SHA-256 before use. The weights are not redistributed in this repository.

The ATRI voice model (`atri48` / `atri_net_g`) belongs to ANIPLEX.EXE / Frontwing. Use it only for personal testing and do not redistribute or sell it.

</details>

## Hardware and NPU status

- **Target device:** Infinix X6857 (MediaTek Dimensity 7300 / MT6878, Android 16).
- **Vocoder and RMVPE pitch:** Dimensity NPU path runs on the target device.
- **HuBERT on MediaTek NPU:** Under active iteration on `main` (`MtkHubert.kt` uses depthwise-mean normalization, `eps` scaled x16, cache key `mtkhub6`, and median cosine verification against CPU). If verification fails or the NPU is slower, inference falls back to CPU automatically.
- **Isolated op testing:** MediaTek NPU operator bisect probes live on the [`npu-probe`](https://github.com/danzfadlullah/MicMask-Plus/tree/npu-probe) branch so `main` stays app-only.

<details>
<summary>Planned work and open items</summary>

- Finish verifying HuBERT NPU speed and accuracy on Dimensity 7300 (`mtkhub6` vs CPU fallback).
- Continue refining the on-device song cover workflow (separation, RVC conversion, and mix-back).
- Keep the English manual and translation keys (`id.json`, `zh.json`) aligned as features change.

</details>

## Build

GitHub Actions is the primary build path because ARM64 hosts cannot run the x86_64 Android NDK toolchain directly.

```bash
# Rolling dev-build
gh workflow run fork-build.yml --ref main -R danzfadlullah/MicMask-Plus -f channel=dev

# Stable release matching versionName in app/build.gradle.kts
gh workflow run fork-build.yml --ref main -R danzfadlullah/MicMask-Plus -f channel=stable
```

<details>
<summary>What CI runs and local build requirements</summary>

The [`fork-build.yml`](.github/workflows/fork-build.yml) workflow installs JDK 17, Android SDK 37, NDK `28.2.13676358`, and CMake `3.22.1`, then runs:

```bash
./gradlew --no-daemon --parallel --build-cache :app:assembleRelease :app:testDebugUnitTest -PsigningProps=signing.properties
```

If `MICMASK_DEBUG_KEYSTORE` is configured in GitHub Secrets, CI signs the release APK with that stable debug keystore before overwriting the `dev-build` release asset. Local builds need the same JDK, SDK, and NDK versions and target `arm64-v8a` only.

</details>

## License and credits

MicMask Plus is a GPL-3.0 fork of [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask). All upstream credits, third-party licenses, and attribution notices remain in [NOTICE.md](NOTICE.md) and [LICENSE](LICENSE).

Only use your own voice or voices you have permission to use. Do not use this app for unauthorized impersonation, fraud, or unlawful content.
