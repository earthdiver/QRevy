# QRevy PWA

[English](README.md) | 日本語

QRevy PWAは、iPhone・Android・パソコンのブラウザーで使えるQRevyです。画像の調整、読めないセルの編集、修復候補の比較ができます。写真とQRコードの内容は端末内で処理し、一度読み込んだ後はオフラインでも動作します。修復結果が元の内容と異なる場合があります。

PWA（Progressive Web App）は、ブラウザーからインストールできるウェブアプリです。インストールと操作は[ユーザーガイド](docs/USER_GUIDE.ja.md)を参照してください。

**メニュー → ヘルプ → バージョン情報**でPWAのバージョンとビルドIDを確認できます。ビルドIDは公開ファイルの内容から生成するため、バージョン番号が同じでも内容が異なれば別のIDになります。オフラインでも確認でき、Gitの情報は不要です。

## ビルドと起動

JDK（Java開発キット）17、Node.js 22以降、QRevyリポジトリ全体のチェックアウトが必要です。Android SDKは不要です。初回のビルドでは依存関係をダウンロードするため、インターネット接続が必要です。

リポジトリのルートで次を実行します。

```bash
bash bootstrap-wrapper.sh
bash scripts/verify-wrapper.sh
cd webApp
npm ci --ignore-scripts
npm run build:engine
npm run build
npm run dev
```

ブラウザーで<http://127.0.0.1:4173>を開きます。`npm run build:engine`・`npm run build`・`npm run test:browser`・`scripts/check-web.sh`はPython 3が必要で、チェックアウトごとに1つのロックを共有します。いずれかの実行中に別のものを起動すると、ファイルを変更せずに終了します。

## 配信する

ほかの端末で使う場合は、`webApp/dist/`の内容をHTTPSで公開し、`dist/_headers`のレスポンスヘッダー、または同等の設定をWebサーバーに適用してください。

| ヘッダー | 目的 |
| --- | --- |
| `Content-Security-Policy` | 同梱のQRリーダーを動かすため、`'wasm-unsafe-eval'`を許可する必要があります。 |
| `Cross-Origin-Opener-Policy`と`Cross-Origin-Embedder-Policy` | **修復を中断**で、区切りのよい時点で探索を止め、それまでに見つかった候補をすべて残せるようにします。これがない場合、中断すると修復はすぐに止まり、最後の自動チェックポイント以降に見つかった候補は失われることがあります。どちらの場合も、編集内容と以前の結果は残ります。 |

## 同梱のQRリーダー

`web/native/`のQRリーダーは、ZXing-C++ 3.2.2をEmscripten 4.0.20でビルドしたもので、静的ビルド時にハッシュを検証します。再ビルドするには、Emscripten 4.0.20を有効にして`webApp/`で`bash scripts/build-native.sh`を実行し、`web/native/manifest.json`を確認・更新します。

## 開発

リポジトリのルートで`bash scripts/check-web.sh`を実行すると、アプリをビルドして自動テストを実行します。テスト用ブラウザーは、`webApp/`で`npx playwright install --with-deps webkit chromium firefox`を一度実行してインストールします。ブラウザーテストは利用可能なCPU数の半分（最小1、最大4）で並列実行します。変更するには`QREVY_BROWSER_WORKERS`に正の整数またはパーセント値を指定します。リポジトリで必要な検証は[AGENTS.md](../AGENTS.md)を参照してください。

`QREVY_BROWSER_CACHE=resume bash scripts/check-web.sh`で、完了済みのブラウザー構成・テストファイル単位を再利用して検証を再開できます。入力と実行環境が一致する場合に限り、有効期限は24時間です。再開後も以前の失敗は残り、解消の確認には新しい全件実行が必要です。`--full`とCIでは常に全件を実行します。`build/browser-validation/`のブラウザーJSONレポートに処理時間のレポートが併設されます。テスト全体・画面遷移・操作・検証待ち・サーバー起動の制限時間は個別に設定できます。詳細は[AGENTS.md](../AGENTS.md)を参照してください。

## ライセンスと方針

Apache License 2.0。リポジトリの[ライセンス](../LICENSE)、[権利表示](NOTICE.md)、[サードパーティーの権利表示](THIRD_PARTY_NOTICES.md)を参照してください。

[プライバシー](PRIVACY.ja.md) · [セキュリティ](SECURITY.ja.md)
