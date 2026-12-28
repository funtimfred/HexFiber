package android.app;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

public class Activity extends Context {
    public static final int RESULT_OK = -1;
    protected void onCreate(Bundle savedInstanceState) {}
    protected void onResume() {}
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {}
    public void setContentView(View v) {}
    public void startActivity(Intent i) {}
    public void startActivityForResult(Intent i, int requestCode) {}
}


