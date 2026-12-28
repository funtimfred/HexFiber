package android.os;

public class Parcel {
    public static Parcel obtain() { return new Parcel(); }
    public void writeStringArray(String[] val) {}
    public byte[] createByteArray() { return new byte[0]; }
    public void recycle() {}
}
