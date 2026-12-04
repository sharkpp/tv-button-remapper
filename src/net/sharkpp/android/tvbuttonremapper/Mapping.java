package net.sharkpp.android.tvbuttonremapper;

public class Mapping {
    public String scan = "";
    public String name = "";
    public String pkg = "";

    public Mapping() {}

    public Mapping(String scan, String name, String pkg) {
        this.scan = scan;
        this.name = name;
        this.pkg = pkg;
    }
}
