package com.cibn.tv;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.widget.Toast;

/** Launcher entry "开启鼠标" — also launchable by voice ("打开开启鼠标"). */
public class MouseOnActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        final boolean ready = MouseSwitch.apply(this, true);
        Toast.makeText(this,
                ready ? "鼠标模式：开" : "鼠标模式：开\n但无障碍服务未启用，请到设置→辅助功能里打开 TV Mouse",
                Toast.LENGTH_LONG).show();
        new Handler().postDelayed(new Runnable() {
            public void run() {
                finish();
            }
        }, ready ? 700 : 2600);
    }
}
