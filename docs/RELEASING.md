# Releasing Moonlight

## The short version

```powershell
# Windows (PowerShell)
.\tools\release.ps1 -Version 2.00.13 -Note "One line: what changed"
```
```bash
# Linux / macOS / Git Bash / Termux
tools/release.sh 2.00.13 "One line: what changed"
```

The script:

1. sets `appVersion` in `app/build.gradle` and the badge in `README.md`,
2. adds the note as the first bullet under `## Highlights` in `app/src/main/assets/whats-new.txt`,
3. runs `node tests/release-check.js` (version, badge and What's New agree, no merge markers, the version is higher than every existing tag),
4. commits as `Release v2.00.13 - <note>` and pushes.

`-NoPush` / `--no-push` stops before the push; `-DryRun` only shows what would change.

## What happens on GitHub

| Branch | Trigger | Result |
| --- | --- | --- |
| `master` / `main` | a pushed commit message with **`Release`** and a version like `v2.00.13` | builds, signs with the live key, publishes the **Release** `v2.00.13` with `moonlight-v2.00.13.apk` (this is what the in-app updater reads) |
| `Testing` | a pushed commit message with a version number | builds a side-by-side `Moonlight Testing` and publishes a **pre-release** (never seen by the updater) |

Every build first runs `node tests/release-check.js`, so a mismatch fails in seconds. The Release text is the top of What's New (`tools/release-notes.js`). Running the workflow by hand from the Actions tab always builds. Only one release build runs at a time.

## Version rules

- `vMAJOR.MID.MINOR`; each release must be higher than the last tag, or phones will not be offered it.
- A redone build of the same version replaces that Release's APK instead of failing.
- Merging `Testing` into `master` brings the Testing version number with it: run the release script afterwards so `master` gets a fresh, higher one.

## When no Release appears

1. Actions → the run → was the **Check the release files** step green? It names the file to fix.
2. Is the build step green but **Publish GitHub Release** skipped? The signing secrets are missing (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`). A debug-signed APK cannot update an installed app, so nothing is published; the log says so.
3. Did the run not start at all? The commit message needs both `Release` and `vX.Y.Z`.
4. Is the new version the same as an existing Release? That Release is updated in place; the app only offers a version higher than the installed one.
