# TV Button Remapper (tv-button-remapper)

Sony BRAVIA XRJ-55X90J のリモコンのサービスボタン（Hulu / Netflix 等）を、
好きなアプリに割り当て直すための自作・軽量リマッパーです。

## なぜこの構成なのか

X90J のサービスボタンは、Android のキーコードでは大半が同一（KEYCODE_BUTTON_9）に
潰れてしまい、システムのグローバルキー処理
（`com.sony.dtv.sonyvendorservice` の GlobalKeyReceiver）が横取りするため、
通常のアプリやユーザー補助サービスからは押下が見えません。
ただしカーネル入力層ではボタンごとに異なる MSC_SCAN が出ています
（実機の `/dev/input/event4` で確認済み）。

そこで本プロジェクトは2層構成にしています。

- **デーモン** (`daemon/buttonremap_daemon.sh`): シェル権限で常駐し、
  `getevent` を監視して MSC_SCAN でボタンを識別し、割当先アプリを起動する。
  あわせてグローバルキー受信コンポーネントの一覧取得と、
  アプリから依頼されたコマンド（pm disable/enable 等）の実行も担う。
- **設定アプリ** (`net.sharkpp.android.buttonremap`): D-pad で操作できる
  設定 UI。マッピングの学習・編集と、受信コンポーネントの無効化/有効化の
  依頼を行う。

両者はファイルブリッジで連携します。共有ディレクトリは
`/sdcard/Android/data/net.sharkpp.android.buttonremap/files/` です。

| ファイル | 書く側 | 内容 |
|---|---|---|
| `mappings.json` | アプリ | `[{"scan":"000c04e6","name":"Hulu","package":"..."}]` |
| `events.log` | デーモン | DOWN イベント (`MSC_SCAN xxxxxxxx`)、64KB 超でローテーション |
| `globalkeys.txt` | デーモン | `dumpsys window policy` から抽出した GlobalKey 行 |
| `commands.txt` | アプリ | 1行1コマンド。デーモンが実行して消去 |
| `status.log` | デーモン | コマンド実行結果・起動ログ |

## セットアップ

前提: テレビで開発者オプションと ADB デバッグ（USB/ネットワーク）を有効化し、
PC から `adb connect <テレビのIP>:5555` できること。

### 1. アプリのインストール

```sh
adb install tv-button-remapper.apk
```

（このリポジトリから作る場合は `./build.sh` で `tv-button-remapper.apk` が生成されます。
ビルドには `~/workspace/tools/` の JDK 17 と Android SDK を使います。）

### 2. デーモンの配置と起動

```sh
adb push daemon/buttonremap_daemon.sh /data/local/tmp/
adb shell "chmod 755 /data/local/tmp/buttonremap_daemon.sh"
adb shell "nohup sh /data/local/tmp/buttonremap_daemon.sh >/data/local/tmp/buttonremap_daemon.log 2>&1 &"
```

停止:

```sh
adb shell "pkill -f buttonremap_daemon"
```

**注意: テレビを再起動するとデーモンは落ちます。再起動後は手順2をもう一度実行してください。**

### 3. アプリ側の使い方

1. アプリ「TV Button Remapper」を開く。
2. 「グローバルキー受信コンポーネント」に一覧が出ていればデーモン連携は OK。
   割り当てを変えたいボタンの受信先（例:
   `com.sony.dtv.sonyvendorservice/com.sony.dtv.sonyvendorservice.remotekey.GlobalKeyReceiver`）
   を「無効化」する。これで元のアプリ起動（および無効時の Play ストア表示）が止まる。
   戻すときは「有効化（戻す）」。
   ※ 無効化/有効化はデーモン経由で数秒以内に実行され、結果は画面下部の
   status.log 表示に出ます。現在有効かどうかはこの画面からは分かりません。
3. 「ボタン追加」を押し、学習画面でリモコンのキーを押す。
   スキャンコードが取得できたら編集画面に進むので、名前を付け、
   「アプリを選ぶ」から割当先を選んで保存する。
4. 以後はそのキーを押すと、デーモンが割当先アプリを起動します。
   マッピング行を選べば名前・割当先の変更や削除ができます。

## 既知の制約（v1）

- **実機未検証**です。ファイルブリッジの形式と getevent の出力形式は
  実機（XRJ-55X90J）で取得したログに合わせてありますが、
  アプリ＋デーモンを通した動作確認はこれからです。
- 入力デバイスは `/dev/input/event4` 固定です（X90J の実測値）。
  別の機種・再ペアリング等で変わる場合はデーモンの `DEVICE` を書き換えてください。
- デーモンの mappings.json パースは簡易実装です。マッピング名や
  パッケージ名に `"` を含む場合は正しく読めません。
- デーモンは再起動で落ちます（上記）。常駐の自動化は今後の課題です。
- 受信コンポーネントの無効化は、そのコンポーネントが担当する
  他のキー（例: BUTTON_8 等、サービスボタン以外の割当がある場合）にも
  影響する可能性があります。様子を見ながら切り戻せるよう、
  有効化コマンドはアプリからいつでも送れます。

## 開発メモ

- ビルド: `./build.sh`（aapt2 → javac → d8 → zipalign → apksigner の手動ビルド。
  Gradle は使っていません）。targetSdk/compileSdk 31、minSdk 23。
- 署名は debug 鍵です。`debug.keystore` は**ビルド再現のためにあえて
  リポジトリに含めています**（配布用キーではありません）。
- git のローカル設定は user.name=`sharkpp`、
  user.email=`sharkpp@users.noreply.github.com` で初期化しています。
  本人の設定に合わせて変更してください。
