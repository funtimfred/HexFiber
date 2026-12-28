package android.content;

import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Resources;
import java.io.File;
import java.io.FileNotFoundException;

public class Context {
    public static final String CLIPBOARD_SERVICE = "clipboard";
    public PackageManager getPackageManager() { return null; }
    public Object getSystemService(String name) { return null; }
    public Resources getResources() { return null; }
    public String getPackageName() { return ""; }
    public File getFilesDir() { return null; }
    public File getExternalFilesDir(String type) { return null; }
    public AssetManager getAssets() { return null; }
    public ContentResolver getContentResolver() { return null; }
}


