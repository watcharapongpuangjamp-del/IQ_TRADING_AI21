# In-App Android Update

## What the update flow does

1. The app checks the Stable Release manifest at:
   `https://github.com/watcharapongpuangjamp-del/IQ_TRADING_AI21/releases/latest/download/update.json`
2. It downloads the APK from this repository's GitHub Release.
3. It verifies the downloaded APK against the manifest SHA-256.
4. Android Package Installer asks the user to confirm the update.
5. Android updates the existing package in place. App-private Room/SQLite data is retained by Android when package ID and signing certificate match.

No uninstall operation is performed by the app.

## Mandatory signing requirement

An in-place update requires all of the following to remain unchanged:

- `applicationId` in `app/build.gradle.kts`
- The signing certificate used by the installed application
- The package's Android user/data identity

The CI debug keystore is generated temporarily when no `debug.keystore.base64` file is present. Such a CI debug APK is for build verification only and is not guaranteed to update an APK installed from another build environment.

For Stable Releases, configure these GitHub Actions repository secrets:

- `RELEASE_KEYSTORE_BASE64`: Base64-encoded original release/upload keystore
- `STORE_PASSWORD`: keystore password
- `KEY_PASSWORD`: password for alias `upload`

The keystore must be the same signing key as the already-installed application. If the original signing key cannot be recovered, Android will reject an in-place update; do not uninstall the existing app as a workaround because that can erase local data.

## Publishing a Stable Release

1. Confirm the release keystore secrets are configured.
2. Push a version tag such as `v1.0.1`.
3. The APK workflow builds a signed release APK, creates `update.json` with the matching SHA-256, and publishes both assets to the GitHub Release.
4. Open Update Center in the app, check the detected version, download, and confirm installation in Android Package Installer.

The release workflow intentionally fails when a version tag is pushed without the required signing secrets.

## Manifest schema

```json
{
  "versionCode": 2,
  "versionName": "v1.0.1",
  "apkUrl": "https://github.com/watcharapongpuangjamp-del/IQ_TRADING_AI21/releases/download/v1.0.1/app-release.apk",
  "sha256": "<64 lowercase hexadecimal characters>",
  "minSupportedVersionCode": 1,
  "channel": "stable",
  "releaseNotes": "IQ Trading AI v1.0.1 update"
}
```

The app accepts only the `stable` channel and APK URLs hosted under this repository's GitHub Release download path. It verifies SHA-256 before offering installation.
