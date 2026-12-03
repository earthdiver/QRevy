# QRevy

English | [Japanese](README.ja.md)

QRevy is an offline Android app for recovering damaged QR codes that ordinary readers cannot decode. You can adjust the image and individual cells, compare repair candidates, and check why each cell was repaired.

It runs on Android 8.0 or later and supports QR Code Model 2, versions 1–40. Model 1, Micro QR, and rMQR codes are not supported.

On iPhone, desktop computers, and other devices, use the browser version, [QRevy PWA](webApp/README.md). It works offline after its first load.

A repaired result is not guaranteed to match the original content. Verify important information by other means.

## Recovery example

| Before repair | After repair | Filled and corrected cells |
| --- | --- | --- |
| ![Synthetic QR code with irregular holes and black damage](docs/examples/bullet-holes/before.png) | ![Repaired QR code](docs/examples/bullet-holes/after.png) | ![Filled cells in blue and corrected cells in orange](docs/examples/bullet-holes/details.png) |

In this synthetic example, 503 of 841 cells (59.8%) are unknown. See [the example](docs/examples/bullet-holes/README.md) for the input files and steps.

## Get started

1. Import an image or a text matrix, or take a photo.
2. Check the result. If ordinary reading fails, quick automatic repair runs (on by default).
3. If needed, open detailed analysis, adjust the grid or cells, and run **Repair**. Compare the candidates before you copy the text or save the repaired QR code as an image.

Your work is saved automatically when you import an input and when you start a repair, so you can resume it later. Changes to settings and cells made in between are saved when you choose **Save** or start a repair. See the [User Guide](docs/USER_GUIDE.en.md) for details.

## Build and install

Install JDK 17 (Java Development Kit) and the Android SDK (Software Development Kit) with SDK Platform 37. Then run:

```bash
bash bootstrap-wrapper.sh
bash scripts/verify-wrapper.sh
./gradlew :androidApp:assembleDebug
```

Install the generated APK (Android application package), `build/androidApp/outputs/apk/debug/androidApp-debug.apk`, on your device.

## Documents

- [User Guide](docs/USER_GUIDE.en.md)
- [Understanding repair results](docs/RECOVERY_RESULT_FIELDS.en.md)
- [QRevy recovery strategy](docs/RECOVERY_STRATEGY.en.md)
- [Text matrix templates](templates/text-matrices/README.md)
- [Privacy](PRIVACY.md)
- [Security](SECURITY.md)

## License

Licensed under the [Apache License 2.0](LICENSE). See [Notices](NOTICE.md) and [Third-party notices](THIRD_PARTY_NOTICES.md) for attribution, trademarks, and dependency licenses.
