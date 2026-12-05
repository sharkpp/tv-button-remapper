package net.sharkpp.android.tvbuttonremapper;

public class Mapping {
    public String scan = "";
    public String name = "";
    public String pkg = "";
    /** 学習時に取得した EV_KEY コード（16進文字列）。旧データでは ""。 */
    public String keyCode = "";

    public Mapping() {}

    public Mapping(String scan, String name, String pkg) {
        this(scan, name, pkg, "");
    }

    public Mapping(String scan, String name, String pkg, String keyCode) {
        this.scan = scan;
        this.name = name;
        this.pkg = pkg;
        this.keyCode = keyCode;
    }
}
