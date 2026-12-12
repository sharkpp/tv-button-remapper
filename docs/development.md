# 開発

## テスト

ADB 層の単体テスト（JVM のみで実行可能）:

```sh
javac -encoding UTF-8 -d /tmp/adbtest \
  src/net/sharkpp/android/tvbuttonremapper/GlobalKeys.java \
  src/net/sharkpp/android/tvbuttonremapper/KeyNames.java \
  src/net/sharkpp/android/tvbuttonremapper/ToastHunt.java \
  src/net/sharkpp/android/tvbuttonremapper/ServiceButtons.java \
  src/net/sharkpp/android/tvbuttonremapper/InputDevices.java \
  src/net/sharkpp/android/tvbuttonremapper/ForegroundApp.java \
  src/net/sharkpp/android/tvbuttonremapper/ReconnectPolicy.java \
  $(find src -path '*adb*' -name '*.java') test/TestMain.java
java -cp /tmp/adbtest TestMain
```

※ この開発 VM では Java のループバック TCP がプロキシに横取りされるため、
モック adbd との統合テストはパイプストリーム経由で接続しています
（プロトコル処理自体は実ソケットと同一経路です）。

## 開発メモ

- ビルド: `./build.sh`（aapt2 → javac → d8 → zipalign → apksigner の手動ビルド。
  Gradle は使っていません）。targetSdk/compileSdk 31、minSdk 23。
- 署名鍵 `debug.keystore` は非公開で、リポジトリには含まれていません
  （.gitignore 済み）。無い場合は build.sh が自動生成します。作り方と
  注意点は README の「署名鍵（keystore）について」を参照してください。
  v3.10 までは鍵をリポジトリに含めていたため、v3.11 で鍵を
  ローテーションしました（旧鍵は git 履歴に残っていますが、
  v3.11 以降の署名とは別物です）。
- git のローカル設定は user.name=`sharkpp`、
  user.email=`sharkpp@users.noreply.github.com` で初期化しています。
  本人の設定に合わせて変更してください。
