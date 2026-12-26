# E4: GitHub Actions APK Release

Companion plan to [README.md](../README.md). Status: **Planned**.

## Goal

Automate building and signing the real-engine **Peanuts Eden** release APK (`dev.nxnative.android.eden`) on GitHub Actions from the `peanuts-eden` branch.

## Plan

- Add `.github/workflows/build-eden.yml` on `peanuts-eden` triggered by `workflow_dispatch` and `v*-eden.*` tags.
- Runner: `ubuntu-24.04` with `zsh`, .NET 10 SDK, Android NDK, Rust, and `fontTools`, caching the `packer/android/build.sh` real-engine stage.
- Signing via repository secrets `NX_SIGN_STORE`, `NX_SIGN_ALIAS`, and `NX_SIGN_PASS`.
- Gradle build flags: `-PnxApp=peanuts -PnxRelease=true -PnxAppId=eden -PnxLabel="Peanuts Eden"`.
- Run verification checks before publishing the APK artifact/release: `tests/test_eden.py`, `packer/tests/test_docs.py`, `scripts/check-min-api.py`, `packer/tests/test_android_api31.py`, and `scripts/check-apk-holes.py`.

## Verification

- Manual `workflow_dispatch` produces a signed installable APK and passes all automated checks.
- Tagged `v*-eden.*` run attaches the signed APK and SHA-256 checksum to the GitHub Release.
