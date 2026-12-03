# Security

English | [Japanese](SECURITY.ja.md)

This policy describes QRevy PWA, the browser version. See [Android app security](../SECURITY.md) for the Android app and for reporting vulnerabilities.

A recovered candidate is not guaranteed to match the original content. Independently verify important information before using it. Recovered content is displayed as text, and web addresses in it never open automatically.

## Workspace files

When you open a workspace file (`.qrpwa`, or the Android-compatible `.qrr`), the app checks its format and integrity. These checks do not show who created the file or whether its contents are genuine. When you attach a source image to a `.qrr` file, make sure it is the image that file was made from.

## Hosting

Serve the app over HTTPS and apply the supplied `dist/_headers` settings, or equivalent settings, on your web server. Keep your browser and operating system up to date.

## Reporting problems

Do not include private QR codes or photos in public bug reports. Use an independently generated QR code that reproduces the problem. See [Privacy](PRIVACY.md) for how data is stored.
