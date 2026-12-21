# PrintPal

Print photos from your Light Phone III Album and notes as text, directly to a
Wi-Fi printer over IPP (the protocol behind AirPrint/Mopria). Built with the
[Light SDK](https://github.com/lightphone/light-sdk) for LightOS.

- **Print a Photo** — pick a photo from the Album (via `LightMedia` /
  `READ_MEDIA_IMAGES`), PrintPal renders it to a one-page PDF (EXIF rotation
  honoured, Letter or A4) and sends it to your printer with IPP Print-Job.
  Copies and paper size are adjustable per print.
- **Print a Code** — scan a code (e.g. one displayed in
  [Passes](https://github.com/fenleon/passes)) with the camera, or type/paste
  its contents; PrintPal re-renders it (QR, Aztec, Data Matrix, PDF417, and
  common 1D formats, via ZXing) and prints it full-page.
- **Print a Note** — type or paste text with the Light keyboard, PrintPal
  wraps and paginates it into a PDF and prints it.
- **Printer Settings** — tap *Discover Printers* (mDNS/DNS-SD browse of
  `_ipp._tcp`, implemented over raw UDP since SDK tools can't use
  `NsdManager`), tap your printer to IPP-probe and save it; or enter its
  IP/hostname manually and tap *Find Printer*. Pick Letter/A4. Settings
  persist on-device. Verified end-to-end on an LP3 + Brother MFC-L3760CDW.
- Every job is also saved as a PDF under the Tool Manager **Printed PDFs**
  directory (`exports/`), so you can download it to a computer and print it
  there if the printer is unreachable. Exports are not backed up.

## Printing codes from Passes — and why PrintPal can't detect Passes

Passes (`com.fenleon.passes`) keeps its codes in a `passes.json` file inside
its own sandboxed files directory, with no Tool Manager provider or other
export. **No SDK tool can read another tool's storage**, and the Light SDK
exposes no package-manager/query API to tools (no `Context`; `getSystemService`,
`contentResolver`, reflection and `startActivity` are all blocked by the SDK
plugin), so PrintPal **cannot detect whether Passes is installed**. The
"Print a Code" entry is therefore always shown and works for any code:
display the code fullscreen in Passes, scan it in PrintPal, print.

Two fidelity notes: PrintPal re-encodes the payload (Passes preserves the
exact scanned symbol grid because re-encodes can differ, e.g. Aztec); the
printed symbol is valid and scannable but may not be module-identical.
Binary payloads (ML Kit raw bytes ≠ text) are flagged in the UI for the
same reason.

## Notes on the Notes tool

Light's built-in Notes tool has **no SDK read API** as of SDK 0.4.7: there is
no notes method in `LightServiceMethod`, and its storage is private to that
app. PrintPal's Note screen therefore takes text directly (type/paste). If
Light exposes a notes-read service method, PrintPal can list real notes —
see the issue draft at the bottom of this file's history / TODO in code
search for `notes` in `../light-sdk/sdk/shared`.

## Printer requirements

- Wi-Fi (IPP) printer on the same network as the phone, IPP enabled
  (most Brother/HP/Epson/Canon Wi-Fi printers; developed against a Brother
  laser). PrintPal speaks plain IPP over port 631 — if your printer only
  accepts IPP over TLS, jobs will fail with an HTTP/connection error and the
  exported PDF is your fallback.
- USB and Bluetooth printers are not supported: the Light SDK permission
  allow-list has no USB/Bluetooth permissions.
- Android's system print spooler (`PrintManager`) cannot be used: SDK tools
  are barred from `getSystemService` / `android.app.*` by the SDK plugin.

## Building locally

This repo is trimmed to the files Light's build server requires
(`gradle.properties`, `tool/lighttool.toml`, `tool/build.gradle.kts`,
`tool/src`). To build locally, copy `tool/` into a checkout of
[lightphone/light-sdk](https://github.com/lightphone/light-sdk) (replacing
the sample `tool/`), set `sdk.dir` in `local.properties`, then:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17   # or any JDK 17
./gradlew :tool:testDebugUnitTest :tool:assembleDebug
```

## Releasing

`.github/workflows/release.yml` builds and publishes a GitHub Release when
you push a tag matching `versionName` in `tool/lighttool.toml`:

```bash
git tag v1.2.1
git push origin v1.2.1
```

CI checks out the Light SDK at the `sdkVersion` pinned in
`gradle.properties`, drops in `tool/`, runs unit tests + lint, builds the
release APK, and attaches `PrintPal-<version>.apk` to the release. Manual
*dispatch* runs build the APK as a workflow artifact without publishing.

For the Light Tool Library, Light's build server builds from the repo
itself (public repo + dashboard registration, see below) — the GitHub
Release APK is for direct sideloading/distribution.

## Installing on a Light Phone III

Debug build, from the light-sdk checkout with the phone on the same network:

```bash
./gradlew :tool:uploadTool -Pdevice.ip=<phone-ip> -Pdevice.token=<tool-manager-key>
```

Or sideload with `adb install tool/build/outputs/apk/debug/tool-debug.apk`
(see the Light SDK README's uploading/dev-mode notes). For the Tool Library,
enable developer mode on the Light dashboard, register this repo, and submit
a build from a public commit.

## Privacy

No analytics, no tracking, no accounts. Photos and notes never leave the
phone except to the printer address you configure, on your own network.
