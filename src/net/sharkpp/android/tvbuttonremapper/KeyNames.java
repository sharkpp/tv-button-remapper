package net.sharkpp.android.tvbuttonremapper;

/**
 * evdev の EV_KEY コードからキーコードの名称を引く。
 * 名称は Linux の input-event-codes.h の KEY_* 名から "KEY_" 接頭辞を
 * 除いたもの（例: KEY_ASSISTANT → "ASSISTANT"、KEY_BACK → "BACK"）。
 *
 * 学習したキーのデフォルト名に使う。Android のキーコード名
 * （KEYCODE_BUTTON_9 など）はサービスボタン7個がすべて同じになって
 * 区別できないため、ボタンごとに異なる evdev 側の名称を使う。
 * 名称表にないコード（X90J のサービスボタンの多くは未定義コード
 * 0x1e6〜0x1ed を使う）は "KEY_01E6" のようなコード表記を返す。
 * Android 依存なし（JVM 単体テスト対象）。
 */
public final class KeyNames {

    private KeyNames() {
    }

    /**
     * EV_KEY コード（16進文字列、InputEventParser の出力形式）から
     * デフォルト名を作る。空・解釈できない場合は "" を返す。
     */
    public static String defaultName(String keyCodeHex) {
        if (keyCodeHex == null) return "";
        String hex = keyCodeHex.trim();
        if (hex.isEmpty()) return "";
        int code;
        try {
            code = Integer.parseInt(hex, 16);
        } catch (NumberFormatException e) {
            return "";
        }
        String name = nameForCode(code);
        if (name != null) return name;
        return "KEY_" + String.format("%04X", code);
    }

    /** コードに対応する名称（"KEY_" 接頭辞なし）。表に無ければ null。 */
    public static String nameForCode(int code) {
        switch (code) {
            case 1: return "ESC";
            case 28: return "ENTER";
            case 102: return "HOME";
            case 103: return "UP";
            case 105: return "LEFT";
            case 106: return "RIGHT";
            case 108: return "DOWN";
            case 113: return "MUTE";
            case 114: return "VOLUMEDOWN";
            case 115: return "VOLUMEUP";
            case 116: return "POWER";
            case 139: return "MENU";
            case 158: return "BACK";
            case 159: return "FORWARD";
            case 163: return "NEXTSONG";
            case 164: return "PLAYPAUSE";
            case 165: return "PREVIOUSSONG";
            case 166: return "STOPCD";
            case 167: return "RECORD";
            case 168: return "REWIND";
            case 172: return "HOMEPAGE";
            case 208: return "FASTFORWARD";
            case 217: return "SEARCH";
            case 0x160: return "OK";
            case 0x161: return "SELECT";
            case 0x164: return "POWER2";
            case 0x165: return "OPTION";
            case 0x166: return "INFO";
            case 0x1e5: return "FN_RIGHT_SHIFT";
            case 0x247: return "ASSISTANT";
            default: return null;
        }
    }
}
