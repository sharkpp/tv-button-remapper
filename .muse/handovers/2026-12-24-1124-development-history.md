# 引き継ぎ書: TV Button Remapper 開発経緯（2026-12-24）

このプロジェクトの経緯・実測・設計判断・未解決事項の引き継ぎ書。
バージョンごとの変更内容は [CHANGELOG.md](../../CHANGELOG.md)、
使い方は [README.md](../../README.md)、テストや開発手順は
[docs/development.md](../../docs/development.md) を参照。

運用ルール: 区切りのいい時（バージョン交付、大きな判断・方針変更、
作業の一区切り）に、会話の要約を `.muse/handovers/` へ
日時付きファイルとして残す。やりとりの中で行い、cron等の
自動実行は使わない。作業を再開するときは最新の引き継ぎ書を読む。

## 現在地

- アプリ: TV Button Remapper
  （`net.sharkpp.android.tvbuttonremapper`）。Sony BRAVIA
  XRJ-55X90J（2021年、Google TV、実機は Android 12 世代、
  MediaTek MT5895、RAM 3 GB）のリモコンのサービスボタン8個
  （Hulu / Netflix / U-NEXT / Prime Video / ABEMA / TSUTAYA TV /
  YouTube / My BRAVIA）を任意のアプリ起動に割り当て直す軽量アプリ。
- 現行版 v3.13（2026-12-13 作成、2026-12-14 push）。
  推奨構成は**上書きモード**（下記）。稼働中の安定性は実機確認済み。
- リポジトリ: github.com/sharkpp/tv-button-remapper（main、MIT）。
  本引き継ぎ書の作成時点の HEAD は `48ce37f`。
- ユーザーの割当例: Huluボタン → NHK ONE、U-NEXTボタン → TVer。

## 決めたことと理由

- **自作する**（2026-12-04〜05）: 既存のリマッパーは機能過多で
  メモリの少ないテレビには重い。キーマッピングとアクション割当を
  アプリ内設定で完結させ、「ボタン追加」の学習フロー
  （キーを押して捕捉→割当先を選ぶ）、追加キーは編集可能。
  デーモン機能は別スクリプトにせずアプリに内蔵する
  （自己ADB接続、入力監視、パッケージ切替、シェル経由の
  アプリ起動、フォアグラウンドサービス）。
- **自己ADB接続が必須**: キー検知には `/dev/input/event4` を
  読む必要があり、開けるのはシェルユーザーだけ。通常アプリに
  権限は無く、アクセシビリティ/前面アプリ経路は実機で盲目と
  確認済み。パッケージの無効化もシェル権限が要る。
  「ADB接続」はテレビ自身の adbd への localhost ループバックで、
  PC 接続ではない。初期設定はテレビだけで完結する
  （開発者向けオプションで「ADBデバッグ」ON →
  許可ダイアログで「常に許可する」。この機種に
  「ネットワークデバッグ」項目は無い）。
- **上書きモードを推奨**（2026-12-07 方針転換、v3.10）:
  当初は sonyvendorservice を無効化して標準動作を止める方式
  だったが、無効化中はリモコンが効かなくなる・テレビ画面が
  真っ黒になる（再起動でも直らず、再有効化で直る）ことが
  実機で確認された。sonyvendorservice は HDMI・チューナー・
  DRM・CEC・リモコン等の中核機能を担うため止めてはいけない。
  上書きモードは有効のまま標準の起動を起こし、起動ディレイ
  （0/900ms）後に割り当てアプリを上から起動する。
  システムトーストも出ず、未割当ボタンは標準動作に戻る。
  無効化方式は非推奨として残してある。
- **操作結果はポップアップ**: 消えるトーストではなく、
  OKを押すまで残るダイアログで出す。
- **署名鍵は非公開**（v3.11 で新規発行）: `debug.keystore` は
  gitignore 済み。失うと署名が変わり再インストールが必要。
  バックアップは Vaultwarden のセキュアノート
  「Android署名鍵バックアップ」に保管。
- **MIT ライセンス**（2026-12-14）: 第三者アセット確認済み。
  ランタイムライブラリ不使用（ADBクライアント等は独自実装）、
  AOSP はプラットフォームAPIのみ、QR画像はビルド時に segno
  （BSD 3-Clause）で生成したもので segno 自体は含まない、
  アイコン・バナーは自作。MIT再配布と矛盾なし。

## 確認済み（実機・証拠あり）

すべて XRJ-55X90J 実機での測定（2026-12-05 中心）。

- サービスボタンはシステムレベルで横取りされ、前面アプリにも
  アクセシビリティにもキーイベントが届かない。
- 生の入力 `/dev/input/event4` では8ボタンすべて異なる
  MSC_SCAN コードを出す:

  | ボタン | MSC_SCAN | EV_KEY |
  |---|---|---|
  | Hulu | 000c04e6 | 01e6 |
  | Netflix | 000c0547 | KEY_ASSISTANT |
  | U-NEXT | 000c04e8 | 01e8 |
  | Prime Video | 000c04ea | 01ea |
  | ABEMA | 000c04e7 | 01e7 |
  | TSUTAYA TV | 000c04e9 | 01e9 |
  | YouTube | 000c04e5 | KEY_FN_RIGHT_SHIFT |
  | My BRAVIA | 000c04ed | 01ed |

- **根本原因**: Android キーコードは Netflix =
  KEYCODE_BUTTON_4 (191)、**残り7個はすべて
  KEYCODE_BUTTON_9 (196)**。アプリレベルのリマッパーで
  「すべて同じ動作」になるのはこのためで、区別できるのは
  evdev の MSC_SCAN だけ。8ボタンすべて sonyvendorservice
  経由で対象パッケージ名が launcherx に渡され起動される
  （無効化されていると Play ストアのページが開く）。
  対象パッケージ: Hulu=`jp.happyon.android`、
  Netflix=`com.netflix.ninja`、U-NEXT=`jp.unext.tv.player`、
  Prime Video=`com.amazon.amazonvideo.livingroom`、
  ABEMA=`tv.abema`、TSUTAYA=`jp.tmediahd.android.tsutaya_tv_atv`、
  YouTube=`com.google.android.youtube.tv`、
  My BRAVIA=`jp.sony.mybravia`。
- グローバルキーテーブル: KEYCODE_BUTTON_4 / 8 / 9 →
  `com.sony.dtv.sonyvendorservice/.remotekey.GlobalKeyReceiver`、
  BUTTON_10 → braviasyncservice、BUTTON_13 → webappruntime、
  KEYCODE_TV・TV_INPUT_*・CONTENTS_MENU → tvx。
- **AOSP の制約**（ソース確認済み）: サードパーティアプリは
  グローバルキーの受信先として自分を登録できない（テーブルは
  フレームワークリソースのみ、実行時追加の手段なし、配信は
  明示的ブロードキャスト）。Android 7 以降、シェル UID は
  パッケージ全体の状態しか変更できず、コンポーネント単位の
  切替は常に拒否される。パッケージ状態の書き戻しは非同期で、
  切替直後の再起動で変更が失われることがある。
- 学習フローは実機で成立（input_event レコード長は16バイト、
  16/24自動判別）。
- 無効化方式のシステムトーストは sonyvendorservice が
  有効でない限り必ず出る（hide でも uninstall --user 0 でも
  消えない）。`cmd appops set com.android.systemui
  TOAST_WINDOW deny` で抑制できることを実機確認し、v3.8 で
  正式設定化（常時／押したときだけ／しない。「押したときだけ」は
  スキャンコード検知時に deny し3.5秒後に戻す）。
- **ADB 署名バグ**（v3.7 で修正）: トークン署名に
  `SHA1withRSA`（再ハッシュ）を使うと adbd に毎回拒否され、
  再接続のたび許可ダイアログ経路に入る。DigestInfo 構築 +
  `NONEwithRSA` が正解（OpenSSL で相互検証済み）。
- 上書きモードで稼働中は、キーが効かなくなることも
  地デジが映らなくなることもなく安定（2026-12-12 実機確認）。
- **長時間オフ後に上書きが効かない問題の原因**: プロセスは
  待機中も生きていた（プロセス死亡説は誤り）。実態は接続
  フラッピングで、待機中はリモコン自体が入力デバイスとして
  消えるため `cat /dev/input/event4` が
  `No such file or directory` で即死し、接続→即死を一晩
  繰り返していた（累計27,038回、別夜は2,217回）。
  adbd のループバック自体は待機中も到達可能。起床後は
  event4 が戻る。起床のきっかけの押下自体はストリームが
  開く前に起きるため捕捉できない。
  対策は v3.12（入力デバイスの動的探索＋起床時の推測上書き）と
  v3.13（待機中の再接続バックオフ最大5分、SCREEN_ON で
  即再接続、接続確立時の前面確認）で実装済み。

## 未確認・未決事項

- **v3.13 の一晩待機テスト未実施**: インストール→一晩待機→
  Huluボタンで起床→最大30秒待って NHK ONE が起動するか、
  接続回数の増え方が2,217回から大幅に減っているか。
  「待機中は画面OFFと判定できる」前提もこのテストで確認できる
  （判定が外れても従来動作に戻るだけで悪化なし）。
- 2026-12-13 朝の起こし方（Huluボタンか電源か）と
  NHK ONE が起動したかどうか（WAKE_OVERRIDE の記録は無かった）。
- GitHub の Description/Topics（提案済み）が適用されたかどうか。
- アプリ内のライセンス画面に MIT の明記が無い
  （次回バージョン上げで追加する）。
- 実機検証は XRJ-55X90J のみ。スキャンコードは実測値で、
  別機種では異なる可能性がある。

## 次の手

1. v3.13 の一晩待機テストの結果を受けて、必要なら
   イベント履歴（INPUT_NODES / STREAM_DIED / WAKE_OVERRIDE）で
   切り分ける。
2. 次回バージョン上げ時に、アプリ内ライセンス画面へ
   MIT の明記を追加する。
3. 区切りのいい時に新しい引き継ぎ書を `.muse/handovers/` へ
   追加する（やりとりの中で。cron等の自動実行は使わない）。

## 経緯の要約

- 2026-12-02: XRJ-55X90J 機能追加3件の検討開始。
  ③は「既存アプリだとサービスボタンがすべて同じ動作になる」
  問題から。
- 2026-12-04: 3件を専用サイドチャットに分離（本件は③）。
  自作アプリ方針を決定。
- 2026-12-05: 実測で仕組みを特定（上記「確認済み」）。
  v1（別デーモン）→ v2（アプリ内蔵・自己ADB）→ v2.5 まで進み
  学習フロー成立。
- 2026-12-06: ADB の実機事実（「ADBデバッグ」ON で待ち受け、
  テレビだけで初期設定完結）とトースト発生元を特定。
- 2026-12-07: 署名バグ修正（v3.7）、トースト抑制確定（v3.8）、
  sonyvendorservice 無効化の副作用判明→上書きモードへ
  方針転換（v3.10）。
- 2026-12-12: 上書きモード安定確認。GitHub 公開、README整理
  （CHANGELOG / docs 分離）。v3.11（動作モード選択、署名鍵
  非公開化）。長時間オフ問題の原因特定、v3.12（動的探索＋
  推測上書き）。
- 2026-12-13: v3.12 実機ログで仮説確定（待機中は event4 自体が
  消える）。v3.13（バックオフ拡大・即再接続・接続確立時確認）。
  署名変更に伴う移行はこの朝までに完了。
- 2026-12-14: ブランチ master→main 改名、MIT ライセンス追加、
  GitHub 用一行概要を提案。
- 2026-12-16: 共同作成者トレーラーのアドレスが実在の他人に
  解決されていたため、全履歴を書き換えて force push
  （この日より前のコミットハッシュは現在の履歴と一致しない。
  旧履歴はローカルの `backup/pre-trailer-rewrite-20261216`
  ブランチ）。Contributors 欄は API 上消去済みで表示追いつき待ち。
- 2026-12-17: 数値入力欄の共通ルール点検。対象の入力欄は
  無く変更なし（テキスト欄はキー編集画面の「ボタンの名前」のみ、
  数値系設定はボタン選択式）。
- 2026-12-24: やりとりの記録をリポジトリに含める指示で
  `docs/history.md` を作成。当初「定期的に」を cron 定期実行と
  解釈して週1回ジョブを設定したが、同日に「自動実行ではなく
  やりとりの中で追記すること」と訂正がありジョブは削除。
  その後、共通ルールとして引き継ぎ書形式
  （`.muse/handovers/`）に作り直す指示があり、本ファイルへ移行した。

## 運用メモ

- push はリポジトリ専用デプロイキーで、SSH承認プロンプトが出る。
  `GIT_SSH_COMMAND="ssh -i ~/.ssh/id_ed25519_github -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new" git push`
  （core.sshCommand はランタイムに剥がされるため環境変数で指定）。
  push 後はリモート HEAD とローカルの一致を確認する。
- コミットには共同作成者トレーラーを付ける:
  `Co-authored-by: sharkpp <sharkpp@users.noreply.github.com>` と
  `Co-authored-by: Muse <muse@users.noreply.invalid>`
  （`.github.com` の方は実在の他人に解決されるので使わない）。
- 既知の制約の詳細は README の「既知の制約」を参照。
