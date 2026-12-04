# TV Button Remapper (tv-button-remapper)

Sony BRAVIA XRJ-55X90J のリモコンのサービスボタン（Hulu / Netflix 等）を、
好きなアプリに割り当て直すための自作・軽量リマッパーです。

## なぜこの仕組みなのか

X90J のサービスボタンは、Android のキーコードでは大半が同一（KEYCODE_BUTTON_9）に
潰れてしまい、システムのグローバルキー処理
（`com.sony.dtv.sonyvendorservice` の GlobalKeyReceiver）が横取りするため、
通常のアプリやユーザー補助サービスからは押下が見えません。
ただしカーネル入力層ではボタンごとに異なる MSC_SCAN が出ています
（実機の `/dev/input/event4` で確認済み）。

通常アプリは `/dev/input` を読めないので、v2 では **アプリ自身が ADB クライアントに
なって TV の adbd（127.0.0.1:5555）に接続**し、シェル権限で以下を行います。
外部ライブラリは使わず、ADB プロトコルの最小クライアントを自前実装しています
（`src/net/sharkpp/android/tvbuttonremapper/adb/`）。

- `getevent -l /dev/input/event4` を常時読み、MSC_SCAN でボタンを識別して
  割当先アプリを起動する（ForegroundService で常駐）
- `dumpsys window policy` からグローバルキー受信コンポーネントの一覧を取得し、
  画面から `pm disable-user --user 0` / `pm enable --user 0` で
  無効化・有効化できる
- 切断時は指数バックオフで自動再接続する

マッピングはアプリ内部ストレージ（`filesDir/mappings.json`）に保存します。
v1 の「別デーモンスクリプト＋ファイルブリッジ」構成は v2 で廃止しました。

### v2.1 での変更

- 受信コンポーネントの無効化／有効化の結果表示を、トーストから
  **OK を押すまで残るダイアログ**に変更（実行コマンド全文・終了コード・
  出力全文・検証結果を表示、本文はスクロール可能）
- シェル実行を「マーカー方式」に変更：コマンド末尾に終了コード付きの
  マーカー行を付け、その行が返るまで読み切ってから完了とする
  （ストリームのクローズだけでは成功扱いしない）
- 実行後に `dumpsys package` で対象コンポーネントが User 0 の
  disabledComponents に入ったか（／抜けたか）を検証して結果に表示する
- グローバルキー表のコンポーネント名で、相対クラス名
  （`.remotekey.GlobalKeyReceiver` 形式）を完全名に展開するよう統一

### v2.2 での変更

- 無効化コマンドを `pm disable` から **`pm disable-user --user 0`** に変更。
  v2.1 の実機テストで、`pm disable`（コンポーネント状態を DISABLED=2 にする）は
  この機種（Android 12）ではシェル UID に禁止されており、
  `SecurityException: Shell cannot change component state for ... to 2`
  （終了コード 255、状態は不変）で失敗することが確定したため。
  `pm disable-user` は DISABLED_USER（=3）に倒す経路で、シェルに許可されている。
  この状態でも対象は User 0 の disabledComponents に載るので、
  実行後検証（dumpsys package）はそのまま機能する
- 有効化（戻し）は **`pm enable --user 0`** に変更。disable-user が付けた
  ユーザー単位の状態を、同じユーザー指定で ENABLED に戻す対のコマンド
- なお、disable-user が実機で実際に通るか・戻しが効くかは **v2.2 では未検証**。
  結果は従来どおりダイアログにコマンド全文・終了コード・出力・検証結果が出るので、
  実機で確認してほしい

## セットアップ

### 前提（初回のみ・PC が必要）

テレビで開発者オプションと ADB デバッグを有効化し、PC からテレビへ
接続できる状態で、次を1回だけ実行してください。

```sh
adb connect <テレビのIP>:5555
adb tcpip 5555
```

これで adbd が TCP モード（ポート 5555）になります。
その後アプリを起動すると、アプリが 127.0.0.1:5555 への接続を試みます。
**初回接続時はテレビ画面に「USB デバッグを許可しますか？」の
RSA 鍵許可ダイアログが出るので、許可してください**
（鍵はアプリ内部ストレージに生成・永続化され、次回以降は自動で認証されます）。

### インストール

```sh
adb install tv-button-remapper.apk
```

（このリポジトリから作る場合は `./build.sh` で `tv-button-remapper.apk` が
生成されます。ビルドには `~/workspace/tools/` の JDK 17 と Android SDK を使います。）

### 使い方

1. アプリ「TV Button Remapper」を開く。常駐サービスが開始され、
   画面上部に ADB 接続状態が出ます。
2. 「グローバルキー受信コンポーネント」の一覧取得を押すと、
   受信先コンポーネントが一覧表示されます。割り当てを変えたいボタンの
   受信先（例:
   `com.sony.dtv.sonyvendorservice/com.sony.dtv.sonyvendorservice.remotekey.GlobalKeyReceiver`）
   を「無効化」すると、元のアプリ起動（および無効時の Play ストア表示）が止まります。
   戻すときは「有効化（戻す）」。
   ※ 現在有効かどうかは画面からは分かりません。
3. 「ボタン追加」を押し、学習画面でリモコンのキーを押す。
   スキャンコードが取得できたら編集画面に進むので、名前を付け、
   「アプリを選ぶ」から割当先を選んで保存します。
4. 以後はそのキーを押すと、常駐サービスが割当先アプリを起動します。
   マッピング行を選べば名前・割当先の変更や削除ができます。

## 既知の制約（v2）

- **実機検証は部分的**です。ADB クライアントのプロトコル処理
  （ヘッダ/チェックサム/公開鍵 blob/署名、モック adbd とのハンドシェイクと
  shell ストリームの往復）は JVM 上の単体テスト（`test/TestMain.java`）で
  確認済みです。実機（XRJ-55X90J）では v2.1 で自己 ADB 接続と結果ダイアログ、
  `pm disable` が SecurityException で失敗することまで確認しましたが、
  v2.2 の `pm disable-user` による無効化と `pm enable` による戻しが
  実機で通るかは未検証です。
- **テレビを再起動すると adbd の TCP モードが解除される場合があります。**
  その場合、サービスは再接続リトライを続けますが、復旧には PC から
  `adb tcpip 5555` の再実行が必要です（BOOT_COMPLETED でサービス自体は
  再開を試みます）。
- 入力デバイスは `/dev/input/event4` 固定です（X90J の実測値）。
  別の機種・再ペアリング等で変わる場合は `AdbManager.INPUT_DEVICE` を
  書き換えてください。
- 受信コンポーネントの無効化は、そのコンポーネントが担当する
  他のキー（例: BUTTON_8 等、サービスボタン以外の割当がある場合）にも
  影響する可能性があります。様子を見ながら切り戻せるよう、
  有効化はアプリからいつでも実行できます。
- v1 から applicationId を変更したため（`net.sharkpp.android.buttonremap` →
  `net.sharkpp.android.tvbuttonremapper`）、v1 とは別アプリとして
  インストールされます。マッピングは引き継がれません。

## テスト

ADB 層の単体テスト（JVM のみで実行可能）:

```sh
javac -encoding UTF-8 -d /tmp/adbtest \
  $(find src -path '*adb*' -name '*.java') test/TestMain.java
java -cp /tmp/adbtest TestMain
```

※ この開発 VM では Java のループバック TCP がプロキシに横取りされるため、
モック adbd との統合テストはパイプストリーム経由で接続しています
（プロトコル処理自体は実ソケットと同一経路です）。

## 開発メモ

- ビルド: `./build.sh`（aapt2 → javac → d8 → zipalign → apksigner の手動ビルド。
  Gradle は使っていません）。targetSdk/compileSdk 31、minSdk 23。
- 署名は debug 鍵です。`debug.keystore` は**ビルド再現のためにあえて
  リポジトリに含めています**（配布用キーではありません）。
- git のローカル設定は user.name=`sharkpp`、
  user.email=`sharkpp@users.noreply.github.com` で初期化しています。
  本人の設定に合わせて変更してください。
