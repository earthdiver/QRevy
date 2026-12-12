# QRevy PWA

English | [Japanese](README.ja.md)

QRevy PWA is the browser version of QRevy for iPhone, Android, and desktop computers. Adjust the image, edit unreadable cells, and compare recovery candidates. Photos and QR code contents are processed on your device, and the app works offline after it has loaded once. A recovered result may differ from the original content.

PWA stands for Progressive Web App, a web app that you can install from the browser. See the [User Guide](docs/USER_GUIDE.en.md) for installation and operation.

Open **Menu → Help → Version information** to see the PWA version and build ID. The build ID fingerprints the published files: builds with different contents have different IDs even when the version number is unchanged. It is available offline and does not require Git metadata.

## Build and run

You need JDK 17 (Java Development Kit), Node.js 22 or later, and a checkout of the complete QRevy repository. The Android SDK is not required. The first build downloads dependencies, so it needs an Internet connection.

From the repository root:

```bash
bash bootstrap-wrapper.sh
bash scripts/verify-wrapper.sh
cd webApp
npm ci --ignore-scripts
npm run build:engine
npm run build
npm run dev
```

Then open <http://127.0.0.1:4173> in a browser. `npm run build:engine`, `npm run build`, `npm run test:browser`, and `scripts/check-web.sh` require Python 3 and share one lock per checkout: while one runs, another stops without changing files.

## Host the app

To use the app on other devices, publish the contents of `webApp/dist/` over HTTPS and apply the response headers in `dist/_headers`, or equivalent settings, on your web server.

| Header | Purpose |
| --- | --- |
| `Content-Security-Policy` | Must allow `'wasm-unsafe-eval'` so the bundled QR reader can run. |
| `Cross-Origin-Opener-Policy` and `Cross-Origin-Embedder-Policy` | Let **Interrupt repair** stop the search at a safe point and keep every candidate found so far. Without them, interrupting stops the repair immediately, and candidates found since the last automatic checkpoint can be lost. Your edits and earlier results are kept either way. |

## Bundled QR reader

The QR reader in `web/native/` is built from ZXing-C++ 3.2.2 with Emscripten 4.0.20, and the static build verifies its hashes. To rebuild it, activate Emscripten 4.0.20, run `bash scripts/build-native.sh` from `webApp/`, then review and update `web/native/manifest.json`.

## Development

From the repository root, `bash scripts/check-web.sh` builds the app and runs its automated tests. Install the test browsers once from `webApp/` with `npx playwright install --with-deps webkit chromium firefox`. Browser tests use half the available CPUs (at least 1, at most 4); set `QREVY_BROWSER_WORKERS` to a positive number or a percentage to change this. For the repository's required checks, see [AGENTS.md](../AGENTS.md).

Browser validation can resume completed project/spec-file units with `QREVY_BROWSER_CACHE=resume bash scripts/check-web.sh`. Inputs and environment must match and receipts expire after 24 hours. A resumed run retains earlier failures; use a fresh complete run to clear them. `--full` and CI always run fresh. Browser JSON reports have companion timing reports under `build/browser-validation/`. Test, navigation, action, assertion, and server budgets are independently configurable; see [AGENTS.md](../AGENTS.md).

## License and policies

Apache License 2.0. See the repository [license](../LICENSE), [notices](NOTICE.md), and [third-party notices](THIRD_PARTY_NOTICES.md).

[Privacy](PRIVACY.md) · [Security](SECURITY.md)
