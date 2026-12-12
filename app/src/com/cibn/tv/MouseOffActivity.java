package com.cibn.tv;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.widget.Toast;

/** Launcher entry "关闭鼠标" — also launchable by voice ("打开关闭鼠标"). */
public class MouseOffActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        MouseSwitch.apply(this, false);
        Toast.makeText(this, "鼠标模式：关", Toast.LENGTH_SHORT).show();
        new Handler().postDelayed(new Runnable() {
            public void run() {
                finish();
            }
        }, 700);
    }
}
