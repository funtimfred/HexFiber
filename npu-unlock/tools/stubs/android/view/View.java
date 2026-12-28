package android.view;

import android.content.Context;

public class View {
    public View() {}
    public View(Context c) {}
    public interface OnClickListener { void onClick(View v); }
    public void setOnClickListener(OnClickListener l) {}
    public void setEnabled(boolean on) {}
    public static final int FOCUS_DOWN = 130;
    public void setPadding(int l, int t, int r, int b) {}
    public void setMinimumHeight(int h) {}
}
