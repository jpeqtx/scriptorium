# SCRIPTORIUM

Android向けの縦書きエディタです。日本語を縦書きで書くことを中心に作りました。電子ペーパー端末やタブレットでの執筆を想定し、白地に黒文字、アニメーションなし、ページ単位の描画で、大きな原稿でも軽く動くようにしています。

## できること

- 縦書き・横書きエディタ: ルビ（青空文庫形式）と傍点、原稿用紙表示、指のスワイプによるスクロール、1ファイル100万字までを設計目標にしています
- 短歌・俳句・川柳モード: 音数（モーラ）の自動カウント、鑑賞モード、画像での共有
- シナリオモード: ポメラDM250相当の帯表示と各種チェック
- 書く・記録の道具一式: ジョッター、バレットジャーナル、日記・日誌、スケジュール、カードデータベース、文献管理（BibTeX/RIS）
- 関数電卓（RPN/中置記法の両対応）
- ターミナル（SSH・端末内シェル・Telnet、複数セッション対応）: SSHでは全画面アプリ（vi/less/tmuxなど）が使え、SFTP転送、ポート転送、履歴・定型文にも対応。USBシリアルコンソールも備えています。ターミナルとシリアル、MQTT、Meshtasticの接続は、アプリが背面にあっても切断するまで維持されます
- Meshtastic MQTTの監視と送信
- EPUB 3.3書き出し、Markdownプレビュー（ルビ・数式・Mermaid対応）

原稿や設定は端末のDocumentsフォルダ内のSCRIPTORIUMフォルダに集約されます。機種変更は、そのフォルダを1つコピーするだけです。

## ダウンロード

[Releases](https://github.com/jpeqtx/scriptorium/releases) から .apk をダウンロードしてインストールしてください。Android 8.0（API 26）以上で動きます。

## ビルド

JDK 17、Gradle 8.10.2、Android SDK（API 34）を使います。

```
cd android
gradle :app:assembleDebug
```

署名鍵はリポジトリに含まれていません。フォント一式（Noto Serif/Sans CJKほか、いずれもオープンフォントライセンスのもの）を `android/app/src/main/assets/fonts/` に、タイトル画像を `android/app/src/main/res/drawable-nodpi/` に置くと、そのままビルドできます。

## 仕様書

- `spec-v0.9.md` — 現在の仕様（v0.8に無い事項はこちらが優先）
- `spec-v0.8.md` — 基礎仕様
- `tests/` — 本体のロジックに対応する参照テスト（Python）

## 作者

YNGMT@Studio Hot Buns
