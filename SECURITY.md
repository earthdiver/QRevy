# Security

English | [Japanese](SECURITY.ja.md)

This policy covers the Android app. For the browser version, see [QRevy PWA security](webApp/SECURITY.md).

A repaired QR code is not guaranteed to match the original content. Verify important information by other means before using it.

## Saved files

Before opening saved work, QRevy checks its file size, integrity, settings, and cell values. Work that fails these checks is not opened; its file is set aside.

Source images are checked separately for integrity, dimensions, and file size. A missing image or one that fails these checks is not used; the work itself, including its history and cell values, can still be opened.

These checks do not encrypt files, and they cannot prevent tampering by an attacker who controls the device or the app. See [Privacy](PRIVACY.md) for storage, deletion, backup exclusion, and export, and the [User Guide](docs/USER_GUIDE.en.md#8-saved-work-compatibility) for compatibility with saved work from older versions.

## Reporting a vulnerability

If GitHub private vulnerability reporting is available under this repository's **Security** tab, use it to report a suspected security or privacy vulnerability. Include the affected version or commit, the impact, and safe reproduction steps. If no private reporting channel is available, do not post vulnerability details publicly.

QR images, recovered content, saved work, and diagnostic output can contain passwords or personal information. Do not include sensitive material in public reports. Use an independently generated synthetic QR code to demonstrate the issue when possible.

Ordinary bugs that do not expose a vulnerability or sensitive data may be reported in a GitHub issue. Include the app version, expected behavior, actual behavior, and reproduction steps.
