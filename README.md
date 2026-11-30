# ClipVault

ClipVault is a Jetpack Compose Android application for downloading public Facebook videos and Reels, playing them in a built-in Media3 ExoPlayer, and saving videos directly to the device Gallery (`Movies/ClipVault`).

## Features

- **Facebook Video & Reel Extraction:** Paste any `facebook.com`, `fb.watch`, or `Share -> ClipVault` link to inspect video metadata and download in HD or SD quality.
- **Direct Save to Gallery:** Automatically or manually export downloaded MP4 videos straight to Android `MediaStore` (`Movies/ClipVault`) so they appear immediately in your device Gallery.
- **Built-in Media3 Video Player:** Full playback controls (play/pause, ±10s seek, progress scrubber, playback speed `0.5x–2.0x`, mute, loop, aspect ratio fit/crop, and landscape fullscreen toggle).
- **Bilingual UI:** Instant in-app switch between **বাংলা (Bengali)** and **English**.

## GitHub Release Direct APK Download

This repository includes `.github/workflows/release.yml` to automatically build a signed Android APK and attach it to a GitHub Release—no extra configuration needed.

### Automatic Release on Push

Simply push or publish the repository to GitHub (`main` or `master` branch). GitHub Actions will automatically build `ClipVault-v1.0.<run>.apk` and publish it under the repository's **Releases** tab for direct download. You can also create a GitHub Release manually (`v1.0.0`) or run **Actions → Build & Publish Release APK** anytime.

*(Optional)* For consistent Play/update signing across releases, add `KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` in **Settings → Secrets and variables → Actions**; otherwise the workflow generates a CI release signing key automatically.
