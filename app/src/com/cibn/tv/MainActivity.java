package com.cibn.tv;

import android.app.Activity;
import android.os.Bundle;

/**
 * Headless entry point.
 *
 * The XGIMI voice assistant launches this activity by package name
 * ("打开优酷"), so it must switch the pointer on and get out of the way:
 * no window is ever drawn (Theme.NoDisplay) and the activity finishes
 * inside onCreate().
 */
public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        final boolean wasOn = MouseSwitch.isOn(this);
        final boolean ready = MouseSwitch.apply(this, true);

        String msg = !ready
                ? "鼠标开不了：辅助功能里的 TV Mouse 没启用"
                : wasOn ? "鼠标已经是开着的（按 MENU 可关闭）" : "鼠标模式：开";
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();

        finish();
        overridePendingTransition(0, 0);
    }
}
