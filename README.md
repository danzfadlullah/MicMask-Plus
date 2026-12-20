# MicMask Plus

A personal fork of [MicMask](https://github.com/Taocrypt/MicMask) (real-time Android voice changer
based on RVC), reworked for personal use on a MediaTek Dimensity 7300 with a **friendly fully
Indonesian UI** and several simplifications. Upstream code remains GPL-3.0; this fork is licensed
under the same GPL-3.0 (see [LICENSE](LICENSE) and [NOTICE.md](NOTICE.md)).

> This is a one-person personal project, not a community release. Upstream fixes and features may
> lag behind in this fork — for the latest official version, using upstream directly is always the
> safe choice.

Indonesian version: [README.id.md](README.id.md) · Upstream English README: [README.en.md](README.en.md) · 上游中文 README：[README.zh.md](README.zh.md)

## What changed from upstream

| Area | MicMask Plus |
|---|---|
| Language | Full Indonesian UI (“kamu” tone, short plain sentences), including display names for preset sound effects |
| Runtime mode | **Shizuku (or ROOT when available) is required** — Normal/speaker mode removed; without permission the app asks you to authorize instead of falling back |
| Built-in model repos | Two repositories are preloaded on first run: the official `cnb.build/taocrypt/MicMask`, then this fork's backup — no URLs to type |
| First-run wizard | One-time guide: downloads the essential models (HuBERT, RMVPE, ATRI synth, sentence model), then **auto-benchmarks** and immediately applies the best tier/vocoder/threads for your device. Re-runnable anytime from Settings → Appearance |
| Experimental features | Every experimental/testing toggle asks first: a dialog explains what will happen, pros, and cons, with a “don't ask again” option per feature |
| Logs | Log export now also writes plain-text copies (`.log`) next to the ZIP, readable without unzipping |
| Identity | Display name “MicMask Plus” (package unchanged, see note below) |

Package note: the package name stays `com.danzfadlullah.micmask` so data and Shizuku authorization
survive the rename.

## Download

- **APK**: rolling [`dev-build`](https://github.com/danzfadlullah/micmask-id/releases/tag/dev-build)
  release (asset `app-debug.apk`, overwritten on every CI build). This repo is public — grab it without
  signing in: <https://github.com/danzfadlullah/micmask-id/releases/download/dev-build/app-debug.apk>
- **Models**: download right inside the app (built-in repos are preloaded), or from the
  [`models-v1`](https://github.com/danzfadlullah/micmask-id/releases/tag/models-v1) backup release —
  see [docs/models-backup.md](docs/models-backup.md) for the SHA-256 table and restore steps.

The primary model source stays the official upstream repository; this fork's backup exists only in
case upstream stops hosting the files. The ATRI voice is a copyrighted character (ANIPLEX.EXE /
Frontwing) — personal use only; do not redistribute or sell.

## Build

CI is the primary build path (local ARM64 hosts cannot run the x86_64 NDK/build-tools):

```bash
gh workflow run fork-build.yml --ref main -R danzfadlullah/micmask-id
```

The `fork-build.yml` workflow installs JDK 17 + Android SDK 37 + NDK 28.2 (cached between runs),
runs `:app:assembleDebug :app:testDebugUnitTest`, and publishes the APK to the `dev-build` release
with a **stable debug keystore** (from a GitHub secret) so updates install directly over previous
builds. Local build requirements are the same (JDK 17, SDK 37, NDK `28.2.13676358`, arm64-v8a only).

## Status & roadmap

- Development device: Infinix X6857 (Dimensity 7300 / MT6878, Android 16).
- Dimensity NPU verified working for the vocoder and RMVPE pitch; HuBERT NPU is not yet available
  (CPU fallback) — the next optimization target.
- Song-cover feature (on-device vocal separation + conversion + mix-back) is planned.

## Credits & license

MicMask Plus is a fork of [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask) by Taocrypt
(GPL-3.0). All upstream credits, third-party licenses, and NOTICE are preserved in
[NOTICE.md](NOTICE.md); upstream documentation (including the manual) lives in the upstream repo and
in this repo's `docs/` folder. Changes in this fork are also licensed under GPL-3.0.

Only use your own voice or voices you are authorized to use. Do not use this fork to impersonate
others without permission, for fraud, or to spread unlawful content.
