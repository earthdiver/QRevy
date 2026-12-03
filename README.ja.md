# QRevy

[English](README.md) | 日本語

QRevyは、通常のリーダーでは読み取れない損傷したQRコードを、オフラインで修復するAndroidアプリです。画像や個々のセルを調整し、修復候補を比較して、各セルを修復した根拠を確認できます。

Android 8.0以降で動作し、QR Code Model 2のバージョン1～40に対応しています。Model 1、Micro QR、rMQRには対応していません。

iPhoneやパソコンなどでは、ブラウザー版の[QRevy PWA](webApp/README.ja.md)を使ってください。初回の読み込み後はオフラインで動作します。

修復結果が元の内容と一致する保証はありません。重要な情報は別の手段でも確認してください。

## 修復例

| 修復前 | 修復後 | 補完・訂正したセル |
| --- | --- | --- |
| ![不規則な穴と黒い損傷がある合成QRコード](docs/examples/bullet-holes/before.png) | ![修復後のQRコード](docs/examples/bullet-holes/after.png) | ![補完したセルを青、訂正したセルをオレンジで表示](docs/examples/bullet-holes/details.png) |

841セル中503セル（59.8%）が不明な合成例です。入力ファイルと手順は[修復例](docs/examples/bullet-holes/README.ja.md)を参照してください。

## 使い始める

1. 画像やテキスト行列を読み込むか、カメラで撮影します。
2. 結果を確認します。通常の読み取りに失敗すると、簡易自動修復が実行されます（初期設定でON）。
3. 必要なら詳細解析で格子や個々のセルを調整し、**修復**を実行します。候補を比較してから、テキストをコピーしたり、修復したQRコードを画像として保存したりします。

作業は読み込み時と修復開始時に自動保存され、後で再開できます。その間に変更した設定やセルの編集は、**保存**を選ぶか修復を始めると保存されます。詳しくは[ユーザーガイド](docs/USER_GUIDE.ja.md)を参照してください。

## ビルドとインストール

JDK（Java開発キット）17と、SDK Platform 37を含むAndroid SDK（ソフトウェア開発キット）を用意し、次のコマンドを実行します。

```bash
bash bootstrap-wrapper.sh
bash scripts/verify-wrapper.sh
./gradlew :androidApp:assembleDebug
```

生成されたAPK（Androidアプリのパッケージ）`build/androidApp/outputs/apk/debug/androidApp-debug.apk`を端末にインストールします。

## 関連文書

- [ユーザーガイド](docs/USER_GUIDE.ja.md)
- [修復結果の見方](docs/RECOVERY_RESULT_FIELDS.ja.md)
- [QRevyの修復戦略](docs/RECOVERY_STRATEGY.ja.md)
- [テキスト行列テンプレート](templates/text-matrices/README.ja.md)
- [プライバシー](PRIVACY.ja.md)
- [セキュリティ](SECURITY.ja.md)

## ライセンス

[Apache License 2.0](LICENSE)で公開しています。著作権表示、商標、依存ライブラリのライセンスは、[権利表示](NOTICE.md)と[サードパーティーの権利表示](THIRD_PARTY_NOTICES.md)を参照してください。
