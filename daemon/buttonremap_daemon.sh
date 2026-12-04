#!/system/bin/sh
# buttonremap_daemon.sh — ボタンリマップ常駐デーモン (XRJ-55X90J 向け v1)
#
# 役割:
#   1. 起動時に dumpsys window policy から GlobalKey 行を globalkeys.txt に書く
#   2. getevent -l /dev/input/event4 を監視し、MSC_SCAN + EV_KEY DOWN を
#      events.log に追記する
#   3. mappings.json の割当に一致するスキャンコードでアプリを起動する
#   4. commands.txt のコマンドを順に実行し、結果を status.log に残す
#
# 共有ディレクトリ (アプリの外部ファイル領域):
#   /sdcard/Android/data/net.sharkpp.android.buttonremap/files/
#
# 起動 (PCから):
#   adb push buttonremap_daemon.sh /data/local/tmp/
#   adb shell "chmod 755 /data/local/tmp/buttonremap_daemon.sh"
#   adb shell "nohup sh /data/local/tmp/buttonremap_daemon.sh >/data/local/tmp/buttonremap_daemon.log 2>&1 &"
# 停止:
#   adb shell "pkill -f buttonremap_daemon"  または daemon.pid の PID を kill
# 注意: テレビの再起動でプロセスは落ちます。再起動後は再度起動してください。

BASE=/sdcard/Android/data/net.sharkpp.android.buttonremap/files
DEVICE=/dev/input/event4
EVENTS_LOG="$BASE/events.log"
STATUS_LOG="$BASE/status.log"
MAPPINGS="$BASE/mappings.json"
COMMANDS="$BASE/commands.txt"
GLOBALKEYS="$BASE/globalkeys.txt"
PIDFILE="$BASE/daemon.pid"
MAPCACHE="$BASE/.mappings.cache"
EVENTS_MAX=65536

mkdir -p "$BASE" 2>/dev/null

# ---------- 多重起動防止 ----------
if [ -f "$PIDFILE" ]; then
    OLDPID=$(cat "$PIDFILE" 2>/dev/null)
    if [ -n "$OLDPID" ] && [ -d "/proc/$OLDPID" ]; then
        echo "already running (pid $OLDPID)" >> "$STATUS_LOG"
        exit 1
    fi
fi
echo $$ > "$PIDFILE"
trap 'rm -f "$PIDFILE"' EXIT INT TERM

log_status() {
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] $*" >> "$STATUS_LOG"
}

# ---------- globalkeys.txt ----------
write_globalkeys() {
    # GlobalKey 本体の見出し行と、各キーの受信コンポーネント行を抽出する
    dumpsys window policy 2>/dev/null | grep -E 'GlobalKey|dispatchWhenNonInteractive' > "$GLOBALKEYS.tmp"
    if [ -s "$GLOBALKEYS.tmp" ]; then
        mv "$GLOBALKEYS.tmp" "$GLOBALKEYS"
    else
        rm -f "$GLOBALKEYS.tmp"
    fi
}

# ---------- events.log ローテーション ----------
rotate_events() {
    if [ -f "$EVENTS_LOG" ]; then
        SIZE=$(wc -c < "$EVENTS_LOG" 2>/dev/null | tr -d ' ')
        case "$SIZE" in ''|*[!0-9]*) SIZE=0 ;; esac
        if [ "$SIZE" -gt "$EVENTS_MAX" ]; then
            tail -c 32768 "$EVENTS_LOG" > "$EVENTS_LOG.tmp" && mv "$EVENTS_LOG.tmp" "$EVENTS_LOG"
        fi
    fi
}

# ---------- mappings.json 参照 ----------
# アプリが書く形式: {"scan":"...","name":"...","package":"..."} の並び。
# 名前やパッケージに '"' を含む場合はこの簡易パースでは扱えない (v1 の制約)。
pkg_for_scan() {
    WANT="$1"
    [ -f "$MAPPINGS" ] || return 1
    # mtime が変わっていたらキャッシュ (scan=package の行形式) を作り直す
    MT=$(stat -c %Y "$MAPPINGS" 2>/dev/null)
    CMT=$(cat "$BASE/.mappings.mtime" 2>/dev/null)
    if [ "$MT" != "$CMT" ] || [ ! -f "$MAPCACHE" ]; then
        : > "$MAPCACHE.tmp"
        grep -o '{[^}]*}' "$MAPPINGS" 2>/dev/null | while IFS= read -r OBJ; do
            S=$(echo "$OBJ" | sed -n 's/.*"scan":"\([^"]*\)".*/\1/p')
            P=$(echo "$OBJ" | sed -n 's/.*"package":"\([^"]*\)".*/\1/p')
            if [ -n "$S" ]; then
                echo "$S=$P" >> "$MAPCACHE.tmp"
            fi
        done
        mv "$MAPCACHE.tmp" "$MAPCACHE"
        echo "$MT" > "$BASE/.mappings.mtime"
    fi
    LINE=$(grep "^$WANT=" "$MAPCACHE" 2>/dev/null | head -n 1)
    if [ -n "$LINE" ]; then
        echo "${LINE#*=}"
        return 0
    fi
    return 1
}

launch_package() {
    PKG="$1"
    [ -z "$PKG" ] && return 0
    monkey -p "$PKG" -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
    if [ $? -ne 0 ]; then
        # フォールバック: カテゴリなし monkey、それもダメなら am start を試す
        monkey -p "$PKG" 1 >/dev/null 2>&1
        if [ $? -ne 0 ]; then
            am start -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER -n "$PKG/" >/dev/null 2>&1
            log_status "launch FAILED: $PKG"
            return 1
        fi
    fi
    log_status "launch: $PKG"
    return 0
}

# ---------- getevent 監視 (バックグラウンド) ----------
watch_events() {
    LAST_SCAN=""
    while true; do
        if [ ! -e "$DEVICE" ]; then
            log_status "waiting for $DEVICE ..."
            sleep 3
            continue
        fi
        getevent -l "$DEVICE" 2>/dev/null | while IFS= read -r LINE; do
            case "$LINE" in
                *MSC_SCAN*)
                    # 行末のトークンがスキャンコード
                    LAST_SCAN=$(echo "$LINE" | awk '{print $NF}')
                    ;;
                *EV_KEY*DOWN*)
                    if [ -n "$LAST_SCAN" ]; then
                        echo "MSC_SCAN $LAST_SCAN" >> "$EVENTS_LOG"
                        PKG=$(pkg_for_scan "$LAST_SCAN")
                        if [ -n "$PKG" ]; then
                            launch_package "$PKG"
                        fi
                    fi
                    ;;
            esac
        done
        log_status "getevent ended; retry in 3s"
        sleep 3
    done
}

# ---------- commands.txt 処理 ----------
process_commands() {
    [ -f "$COMMANDS" ] || return 0
    [ -s "$COMMANDS" ] || { rm -f "$COMMANDS"; return 0; }
    TMP="$BASE/.commands.running"
    mv "$COMMANDS" "$TMP" 2>/dev/null || return 0
    while IFS= read -r CMD; do
        case "$CMD" in
            ''|'#'*) continue ;;
        esac
        log_status "command: $CMD"
        # アプリ自身が書いたコマンドのみが来る前提で eval 実行する
        eval "$CMD" >> "$STATUS_LOG" 2>&1
        log_status "command done (exit $?)"
    done < "$TMP"
    rm -f "$TMP"
}

# ---------- メイン ----------
log_status "daemon start (pid $$)"
write_globalkeys
log_status "globalkeys.txt written"

watch_events &
WATCH_PID=$!

COUNT=0
while true; do
    process_commands
    rotate_events
    COUNT=$((COUNT + 1))
    # およそ60秒ごとに globalkeys.txt を更新する
    if [ $((COUNT % 30)) -eq 0 ]; then
        write_globalkeys
    fi
    sleep 2
done
