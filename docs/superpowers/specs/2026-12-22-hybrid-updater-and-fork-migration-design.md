# Hybrid In-App Updater, Fork Migration, and Stable Release Design

**Date:** 2026-12-22
**Repo:** `danzfadlullah/MicMask-Plus`
**Size:** Medium (existing updater re-enabled + hybrid channel logic + CI release workflow + repo link migration)

## Intent & Why

MicMask Plus already inherits upstream's updater (`Updater.kt`, `UpdateService.kt`, `UpdateUi.kt`), but it is disabled (`DISABLED_IN_FORK = true`), still points at `Taocrypt/MicMask`, lacks a visible check-for-updates row in `AboutPage.kt`, and only ships a rolling `dev-build` prerelease.

The owner wants:
1. A **hybrid** in-app updater (Option 3): **Stable** channel follows versioned `v*` GitHub Releases, **Dev** channel follows the rolling `dev-build` prerelease.
2. Active `Taocrypt/MicMask` references migrated to `danzfadlullah/MicMask-Plus`.
3. The resulting build published as a **stable GitHub Release** (using the existing `MICMASK_DEBUG_KEYSTORE` signing secret so it installs over existing builds).

## Goals

- Enable `Updater` pointing to `danzfadlullah/MicMask-Plus` (`REPO`, `RELEASES`, `API_LIST`, `FEED_TAG`, `UPDATE_JSON`).
- Support two update channels in `Updater` and `AboutPage.kt`:
  - **Stable** (`channel = 0`, default): fetches the latest non-draft, non-prerelease versioned tag (`v*`), ignoring `dev-build`, `models-v1`, `update-feed`, and `ts-plugin-*`.
  - **Dev** (`channel = 1`): fetches the rolling `dev-build` release manifest (`update.json`), detecting updates when `buildStamp` differs from `BuildConfig.BUILD_STAMP` (or remote version is newer).
- Fix `verKey()` so fork suffixes like `2.1.4-id.4` are ordered properly (`2.1.4-id.4 < 2.1.4-id.5 < 2.1.5`) instead of collapsing into `alpha` stage `0`.
- Verify APK **SHA-256** (when provided by `update.json` or release digest) and exact file size before invoking the Android package installer.
- Restore **Check for updates**, **Update channel (Stable / Dev)**, **Auto-check on launch**, and **Download mirrors** entries inside **About → Version info**, with English base strings and matching `id.json` / `zh.json` translations.
- Migrate active `Taocrypt/MicMask` app links to `danzfadlullah/MicMask-Plus` (`AboutLinks.HOME`, `RELEASES`, `ISSUES`, `fetchStars()`, `Updater`, and optionally `SPONSORS` / `OfficialRepo` / `LinkTailscale` / `TsPlugin` pending owner confirmation).
- Extend `.github/workflows/fork-build.yml` so:
  - Pushing a `v*` tag or manually dispatching with `mode=stable` publishes a **stable** GitHub Release (`app-release.apk` + `update.json` with SHA-256, size, `buildStamp`, and notes) signed with `MICMASK_DEBUG_KEYSTORE`.
  - Dispatching with `mode=dev` (default) updates the rolling `dev-build` prerelease with `app-release.apk` + `update.json`.
- Publish the first stable release from this repo as **`v1.0.0`** (`versionName = "1.0.0"`, `versionCode = 208` so it stays strictly above `207` and installs cleanly over existing APKs). Note: `2.x` belongs to upstream `Taocrypt/MicMask`; the fork restarts its own version line at `1.0.0`.

## Non-Goals / Anti-Goals

- Do **not** remove GPL-3.0 upstream credit/attribution to `Taocrypt/MicMask` in `LICENSE`, `NOTICE.md`, or README credit sections.
- Do **not** silently repoint live downloads (Tailscale `.so` plugin or `cnb.build/taocrypt/MicMask` full voice catalog) to URLs that return 404 or drop existing voices.
- Do **not** use `ANDROID_KEYSTORE_BASE64` (not present in fork secrets); use `MICMASK_DEBUG_KEYSTORE` so installed devices keep seamless in-place upgrades.
- Do **not** fabricate sponsor lists, star counts, or changelog claims.

## Approaches Considered

1. **Rolling `dev-build` only (`update.json` + `buildStamp`):** Simplest CI, zero tags, but no clean stable release pinning.
2. **Versioned `v*` releases only:** Clean tags and changelogs, but every test build would require a manual tag bump.
3. **Hybrid Stable (`v*`) + Dev (`dev-build`) — SELECTED:** Gives deliberate stable releases for daily use and rolling `dev-build` updates for testing, reusing the existing `Updater` + `UpdateDialog` + `UpdateService` architecture and `MICMASK_DEBUG_KEYSTORE` signing.

## Technical Design

### 1. `Updater.kt`
- Set `DISABLED_IN_FORK = false`.
- Change `REPO = "https://github.com/danzfadlullah/MicMask-Plus"` and `API_LIST = "https://api.github.com/repos/danzfadlullah/MicMask-Plus/releases?per_page=20"`.
- Add `DEV_TAG = "dev-build"` and `DEV_UPDATE_JSON = "$RELEASES/download/$DEV_TAG/update.json"`.
- Add `Asset.sha256: String? = null` and `Release.buildStamp: String? = null`.
- Add `channel(ctx)` / `setChannel(ctx, ch)` (default: `false` / Stable, reusing `upd_beta` pref key so `betaChannel` callers stay compatible).
- Update `verKey()` / `isNewer()` (pure, unit-tested):
  - Parse `major.minor.patch`, optional prerelease (`alpha`=0, `beta`=1, `rc`=2, none=3), optional prerelease number, and optional fork `-id.N` patch number (`stage = 3`, `forkPatch = N`).
  - `2.1.4-id.4` counts as **stable** (`isPre == false`) and orders `2.1.4 < 2.1.4-id.4 < 2.1.4-id.5 < 2.1.5`.
- `isUpdateAvailable(r, currentVersion, currentStamp, isDev)`:
  - Stable: `isNewer(r.tag, currentVersion)`.
  - Dev: if both `r.buildStamp` and `currentStamp` are non-blank and `currentStamp` does not start with `local-`, compare `r.buildStamp != currentStamp`; otherwise fall back to `isNewer(r.tag, currentVersion)` or `r.tag == DEV_TAG` when remote stamp exists.
- `fetchRelease(ctx)`:
  - **Dev channel**: read `dev-build/update.json` (via user mirrors/direct, then fallback mirror candidates if auto mode), or fall back to GitHub Releases API entry for `dev-build` (using `updated_at` / `target_commitish` / asset `digest`).
  - **Stable channel**: query GitHub Releases API for non-draft, non-prerelease versioned tags matching `^v?\d` (excluding `dev-build`, `models-v1`, `update-feed`, `ts-plugin-*`), falling back to `update-feed/stable.json` if API is unreachable.
- `fetchTo(...)`: add SHA-256 verification when `asset.sha256` is present (delete `.part` and fail on mismatch). Also reuse cached file only if both size and SHA-256 match.
- Clean up notification titles from `"Downloading MicMask {0}"` to `"Downloading MicMask Plus {0}"`.

### 2. `AboutPage.kt` & `V2App.kt`
- Repoint `AboutLinks.HOME`, `RELEASES`, `ISSUES`, and `fetchStars()` to `danzfadlullah/MicMask-Plus`.
- Update header title `"MicMask"` → `"MicMask Plus"` and footer notice to credit upstream + fork cleanly.
- Under **Version info** card in `AboutPage.kt`, restore:
  - **Check for updates** row showing current state (Idle / Checking / Up to date / New version / Downloading / Failed) and opening `UpdateDialog` or starting check.
  - **Update channel** selector (`Stable` / `Dev rolling`).
  - **Auto-check on launch** toggle.
  - **Download mirrors** link (`openMirrors`).
- Remove `BeaconSlotLink("update", ...)` dependency from blocking anything (it already hides when `BeaconHub.enabled == false`).
- Keep `app/src/main/assets/i18n/id.json` and `zh.json` in sync for any new/modified English UI keys.

### 3. Remaining `Taocrypt/MicMask` References (Approved)
- **Migrated:** `Updater.kt`, `AboutLinks.HOME/RELEASES/ISSUES`, `fetchStars()`, `LinkTailscale.kt` (`ts-plugin-v0.1.1` mirrored), and `TsPlugin.kt` (`ts-plugin-v0.1.0` mirrored).
- **Model repos (`PresetRepos.kt` & `OfficialRepo.kt`):** Keep `cnb.build/taocrypt/MicMask` so the full 14 voices + TTS/MeanVC2 stay accessible, and update `OfficialRepo.isOfficial()` to recognize **both** `taocrypt/micmask` and `danzfadlullah/micmask-plus`.
- **Upstream sponsorship / community:** Hide Taocrypt's Afdian sponsor wall in `AboutPage.kt` (`DONATE = ""`, `SPONSORS = emptyList()`) and replace footer copyright notice cleanly so upstream is credited without posing as the fork maintainer.
- **Website (`DownloadNet.kt`):** Keep `ResourcePage.SITE` pointing to `https://micmask.taocrypt.com/` (upstream resource mirror) unless a fork site is added later.

### 4. CI Workflow (`.github/workflows/fork-build.yml`)
- Triggers: `workflow_dispatch` (with `channel` input: `dev` or `stable`, default `dev`) and `push` on `tags: ['v*']`.
- Always builds `:app:assembleRelease :app:testDebugUnitTest -PsigningProps=signing.properties` using `MICMASK_DEBUG_KEYSTORE`.
- Computes `BUILD_STAMP` (from `GITHUB_SHA` + `GITHUB_RUN_ID`), APK size, and SHA-256.
- Generates `update.json`:
  ```json
  {
    "version": "<versionName>",
    "tag": "<tag>",
    "build_stamp": "<GITHUB_SHA[0:12]>-<GITHUB_RUN_ID>",
    "notes": "<commit subject or tag notes>",
    "assets": [
      {
        "name": "app-release.apk",
        "url": "https://github.com/danzfadlullah/MicMask-Plus/releases/download/<tag>/app-release.apk",
        "size": 12345678,
        "sha256": "<hex>"
      }
    ]
  }
  ```
- If `stable` (or `refs/tags/v*`): verifies tag matches `v<versionName>`, creates/updates the **non-prerelease** release `v<versionName>` with `app-release.apk` + `update.json`, AND updates `update-feed/stable.json`.
- If `dev`: replaces rolling prerelease `dev-build` with `app-release.apk` + `update.json`.

### 5. Unit Tests
- Add `app/src/test/kotlin/com/taocrypt/micmask/UpdaterTest.kt` covering:
  - `verKey` / `isNewer` for `2.1.4`, `2.1.4-alpha.1`, `2.1.4-id.4`, `2.1.4-id.5`, `2.1.5`
  - `isPre` (`2.1.4-id.4` is stable, `2.1.4-beta.1` is pre)
  - `isUpdateAvailable` for Stable vs Dev (`buildStamp` matching, mismatching, `local-` guard)
  - `update.json` parsing including `build_stamp` and `sha256`
- Update `OfficialRepoTest.kt` if `OfficialRepo` accepts `danzfadlullah/MicMask-Plus`.
- Run `:app:testDebugUnitTest` via GitHub Actions (`fork-build.yml`) to verify compilation + unit tests before finalizing the stable release.
