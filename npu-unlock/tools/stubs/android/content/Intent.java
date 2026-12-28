package android.content;

import android.net.Uri;

public class Intent {
    public static final int FLAG_GRANT_READ_URI_PERMISSION = 1;
    public static final int FLAG_ACTIVITY_NEW_TASK = 2;
    public static final String ACTION_VIEW = "android.intent.action.VIEW";
    public static final String ACTION_OPEN_DOCUMENT = "android.intent.action.OPEN_DOCUMENT";
    public static final String CATEGORY_OPENABLE = "android.intent.category.OPENABLE";
    public Intent(String action) {}
    public Intent(String action, Uri uri) {}
    public Intent setDataAndType(Uri uri, String type) { return this; }
    public Intent setType(String type) { return this; }
    public Intent addCategory(String category) { return this; }
    public Uri getData() { return null; }
    public Intent addFlags(int f) { return this; }
}


