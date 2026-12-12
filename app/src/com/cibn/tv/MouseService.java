package com.cibn.tv;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * D-pad driven pointer. Node-based clicking (ACTION_CLICK) is the primary path
 * because it is the only injection method available before Android 7.0 (API 24).
 * When no clickable node sits under the cursor we fall back to a real touch tap
 * through "su -c input tap", which works on rooted boxes.
 */
public class MouseService extends AccessibilityService {

    private static final String PREF = "mouse";
    private static final String K_ON = "active";
    private static final String K_SPEED = "speed";

    private WindowManager wm;
    private View dot;
    private View hl;
    private WindowManager.LayoutParams dotLp;
    private WindowManager.LayoutParams hlLp;

    private int cx, cy;
    private int screenW = 1920, screenH = 1080;
    private int dotSize, hlStroke;

    private final Handler h = new Handler();
    private int moveDir = 0;
    private long holdStart = 0;
    private int speed = 4;
    private volatile boolean active = true;

    private volatile boolean suReady = false;

    private AccessibilityNodeInfo candClick;
    private int candClickArea;
    private AccessibilityNodeInfo candAny;
    private int candAnyArea;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        active = sp.getBoolean(K_ON, true);
        speed = sp.getInt(K_SPEED, 4);

        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        Point p = new Point();
        try {
            wm.getDefaultDisplay().getSize(p);
            screenW = p.x;
            screenH = p.y;
        } catch (Throwable t) {
            /* keep defaults */
        }

        float d = getResources().getDisplayMetrics().density;
        dotSize = (int) (22 * d);
        hlStroke = Math.max(2, (int) (2 * d));

        cx = screenW / 2;
        cy = screenH / 2;

        dot = new View(this);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(0x55000000);
        dg.setStroke(hlStroke, 0xFFFFFFFF);
        dot.setBackgroundDrawable(dg);
        dotLp = lp(dotSize, dotSize, cx - dotSize / 2, cy - dotSize / 2);

        hl = new View(this);
        GradientDrawable hg = new GradientDrawable();
        hg.setShape(GradientDrawable.RECTANGLE);
        hg.setColor(0x2200E5FF);
        hg.setStroke(hlStroke, 0xCC00E5FF);
        hl.setBackgroundDrawable(hg);
        hlLp = lp(8, 8, 0, 0);
        hlLp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;

        try {
            if (active) {
                wm.addView(hl, hlLp);
                wm.addView(dot, dotLp);
                android.util.Log.i("TVMouse", "overlay added w=" + screenW + " h=" + screenH + " dot=" + dotSize);
            }
        } catch (Throwable t) {
            android.util.Log.e("TVMouse", "overlay add failed: " + t);
        }

        detectSu();
        ensureTapDaemon();
        registerCmdReceiver();
        startHttp();
    }

    // -------------------------------------------------------------- http switch

    private ServerSocket httpSrv;

    private void startHttp() {
        if (httpSrv != null) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    final ServerSocket ss = new ServerSocket(8899);
                    httpSrv = ss;
                    android.util.Log.i("TVMouse", "http switch listening on :8899");
                    while (true) {
                        Socket s = null;
                        try {
                            s = ss.accept();
                            handleHttp(s);
                        } catch (Throwable t) {
                            /* keep serving */
                        } finally {
                            try {
                                if (s != null) s.close();
                            } catch (Throwable t) {
                                /* ignore */
                            }
                        }
                    }
                } catch (Throwable t) {
                    android.util.Log.e("TVMouse", "http switch failed: " + t);
                }
            }
        }).start();
    }

    private void handleHttp(Socket s) throws Exception {
        InputStream in = s.getInputStream();
        byte[] buf = new byte[1024];
        int n = in.read(buf);
        if (n <= 0) return;
        String head = new String(buf, 0, n, "UTF-8");
        String path = "/";
        String[] parts = head.split(" ");
        if (parts.length > 1) path = parts[1];

        String body;
        if (path.startsWith("/on")) {
            body = "ON";
            postSet(true);
        } else if (path.startsWith("/off")) {
            body = "OFF";
            postSet(false);
        } else if (path.startsWith("/toggle")) {
            body = "TOGGLE";
            postToggle();
        } else {
            body = active ? "ON" : "OFF";
        }

        byte[] b = body.getBytes("UTF-8");
        String resp = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(resp.getBytes("UTF-8"));
        out.write(b);
        out.flush();
        android.util.Log.i("TVMouse", "http " + path + " -> " + body);
    }

    private void postSet(final boolean want) {
        h.post(new Runnable() {
            public void run() {
                setActive(want);
            }
        });
    }

    private void postToggle() {
        h.post(new Runnable() {
            public void run() {
                toggle();
            }
        });
    }

    // ------------------------------------------------------------- cmd receiver

    private BroadcastReceiver cmdRx;

    private void registerCmdReceiver() {
        try {
            if (cmdRx != null) return;
            cmdRx = new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) {
                    boolean want = i.getBooleanExtra(MouseSwitch.EXTRA_ON, true);
                    android.util.Log.i("TVMouse", "cmd on=" + want + " active=" + active);
                    setActive(want);
                }
            };
            registerReceiver(cmdRx, new IntentFilter(MouseSwitch.ACTION_CMD));
        } catch (Throwable t) {
            android.util.Log.e("TVMouse", "cmd receiver failed: " + t);
        }
    }

    private void unregisterCmdReceiver() {
        try {
            if (cmdRx != null) unregisterReceiver(cmdRx);
        } catch (Throwable t) {
            /* ignore */
        }
        cmdRx = null;
    }

    private void setActive(boolean want) {
        if (want == active) {
            if (want) {
                applyCursor();
                scheduleHighlight(60);
            }
            return;
        }
        toggle();
    }

    // ------------------------------------------------------------- tap daemon

    private boolean touchDevicePresent() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new java.io.FileInputStream("/proc/bus/input/devices")));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("dsh-tv-touch")) return true;
            }
        } catch (Throwable t) {
            /* ignore */
        } finally {
            try {
                if (br != null) br.close();
            } catch (Throwable t) {
                /* ignore */
            }
        }
        return false;
    }

    private void ensureTapDaemon() {
        File uin = new File("/dev/uinput");
        android.util.Log.i("TVMouse", "uinput exists=" + uin.exists() + " canWrite=" + uin.canWrite());
        if (touchDevicePresent()) {
            android.util.Log.i("TVMouse", "tap daemon already running");
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    File out = new File(getFilesDir(), "tvctl-touch");
                    if (!out.exists() || out.length() == 0) {
                        InputStream in = getAssets().open("tvctl-touch");
                        FileOutputStream fo = new FileOutputStream(out);
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                        fo.close();
                        in.close();
                    }
                    out.setExecutable(true, false);
                    try {
                        Runtime.getRuntime().exec(new String[]{"chmod", "755", out.getAbsolutePath()}).waitFor();
                    } catch (Throwable t) {
                        /* ignore */
                    }
                    Runtime.getRuntime().exec(new String[]{out.getAbsolutePath(), "daemon"});
                    Thread.sleep(1500);
                    android.util.Log.i("TVMouse", "spawned daemon, device present=" + touchDevicePresent());
                } catch (Throwable t) {
                    android.util.Log.e("TVMouse", "tap daemon spawn failed: " + t);
                }
            }
        }).start();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (active) scheduleHighlight(140);
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        unregisterCmdReceiver();
        removeOverlay();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        unregisterCmdReceiver();
        removeOverlay();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ helpers

    public static boolean isRunning(Context c) {
        try {
            String s = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return s != null && s.contains(c.getPackageName() + "/");
        } catch (Throwable t) {
            return false;
        }
    }

    private WindowManager.LayoutParams lp(int w, int hh, int x, int y) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams();
        p.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        p.format = PixelFormat.TRANSLUCENT;
        p.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.width = w;
        p.height = hh;
        p.x = x;
        p.y = y;
        return p;
    }

    private void removeOverlay() {
        h.removeCallbacksAndMessages(null);
        try {
            if (dot != null && dot.getParent() != null) wm.removeView(dot);
        } catch (Throwable t) {
            /* ignore */
        }
        try {
            if (hl != null && hl.getParent() != null) wm.removeView(hl);
        } catch (Throwable t) {
            /* ignore */
        }
    }

    private void toast(String s) {
        try {
            Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            /* ignore */
        }
    }

    private void save() {
        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                .putBoolean(K_ON, active).putInt(K_SPEED, speed).commit();
    }

    // ------------------------------------------------------------- mouse toggle

    private void toggle() {
        active = !active;
        save();
        // Take the accessibility list for ourselves while the pointer is on, and
        // hand the other services back when it goes off (this ROM only feeds the
        // key filter to a single service).
        boolean synced = MouseSwitch.syncList(this, active);
        android.util.Log.i("TVMouse", "toggle on=" + active + " listSynced=" + synced);
        if (active) {
            try {
                if (dot.getParent() == null) wm.addView(dot, dotLp);
                if (hl.getParent() == null) wm.addView(hl, hlLp);
            } catch (Throwable t) {
                /* ignore */
            }
            applyCursor();
            scheduleHighlight(60);
            toast("Mouse ON");
        } else {
            h.removeCallbacks(step);
            moveDir = 0;
            try {
                if (dot.getParent() != null) wm.removeView(dot);
                if (hl.getParent() != null) wm.removeView(hl);
            } catch (Throwable t) {
                /* ignore */
            }
            toast("Mouse OFF");
        }
    }

    // ---------------------------------------------------------------- key input

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        int act = event.getAction();
        android.util.Log.i("TVMouse", "key kc=" + kc + " act=" + act + " rep=" + event.getRepeatCount() + " active=" + active);

        if (kc == KeyEvent.KEYCODE_MENU) {
            if (act == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) toggle();
            return true;
        }
        if (!active) return false;

        switch (kc) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (act == KeyEvent.ACTION_DOWN) {
                    if (event.getRepeatCount() == 0) startMove(kc);
                } else if (act == KeyEvent.ACTION_UP) {
                    stopMove();
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (act == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) click();
                return true;

            case KeyEvent.KEYCODE_VOLUME_UP:
                if (act == KeyEvent.ACTION_DOWN) {
                    if (speed < 12) speed++;
                    save();
                    toast("Pointer speed " + speed);
                }
                return true;

            case KeyEvent.KEYCODE_VOLUME_DOWN:
                if (act == KeyEvent.ACTION_DOWN) {
                    if (speed > 0) speed--;
                    save();
                    toast("Pointer speed " + speed);
                }
                return true;

            default:
                return false;
        }
    }

    private void startMove(int kc) {
        moveDir = kc;
        holdStart = SystemClock.uptimeMillis();
        h.removeCallbacks(step);
        h.post(step);
    }

    private void stopMove() {
        moveDir = 0;
        h.removeCallbacks(step);
    }

    private final Runnable step = new Runnable() {
        public void run() {
            if (moveDir == 0 || !active) return;
            long held = SystemClock.uptimeMillis() - holdStart;
            int base = 2 + speed;
            int d = base + (int) (held / 70);
            int max = base * 7;
            if (d > max) d = max;

            if (moveDir == KeyEvent.KEYCODE_DPAD_UP) cy -= d;
            else if (moveDir == KeyEvent.KEYCODE_DPAD_DOWN) cy += d;
            else if (moveDir == KeyEvent.KEYCODE_DPAD_LEFT) cx -= d;
            else if (moveDir == KeyEvent.KEYCODE_DPAD_RIGHT) cx += d;

            clamp();
            applyCursor();
            scheduleHighlight(110);
            h.postDelayed(this, 16);
        }
    };

    private void clamp() {
        int m = dotSize / 2;
        if (cx < m) cx = m;
        if (cx > screenW - m) cx = screenW - m;
        if (cy < m) cy = m;
        if (cy > screenH - m) cy = screenH - m;
    }

    private void applyCursor() {
        try {
            dotLp.x = cx - dotSize / 2;
            dotLp.y = cy - dotSize / 2;
            if (dot != null && dot.getParent() != null) wm.updateViewLayout(dot, dotLp);
        } catch (Throwable t) {
            /* ignore */
        }
    }

    // ---------------------------------------------------------------- highlight

    private void scheduleHighlight(int delay) {
        h.removeCallbacks(hlTask);
        h.postDelayed(hlTask, delay);
    }

    private final Runnable hlTask = new Runnable() {
        public void run() {
            if (!active) return;
            nodeAt(cx, cy);
            Rect r = new Rect();
            AccessibilityNodeInfo target = candClick != null ? candClick : candAny;
            if (target == null) {
                try {
                    if (hl.getParent() != null) wm.removeView(hl);
                } catch (Throwable t) {
                    /* ignore */
                }
                return;
            }
            target.getBoundsInScreen(r);
            try {
                int pad = hlStroke;
                hlLp.x = Math.max(0, r.left - pad);
                hlLp.y = Math.max(0, r.top - pad);
                hlLp.width = Math.min(screenW - hlLp.x, r.width() + pad * 2);
                hlLp.height = Math.min(screenH - hlLp.y, r.height() + pad * 2);
                if (hl.getParent() == null) wm.addView(hl, hlLp);
                else wm.updateViewLayout(hl, hlLp);
            } catch (Throwable t) {
                /* ignore */
            }
        }
    };

    // -------------------------------------------------------------------- click

    private void click() {
        nodeAt(cx, cy);
        boolean ok = false;
        AccessibilityNodeInfo c = candClick;
        while (c != null) {
            if (c.isClickable()) {
                ok = c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                break;
            }
            c = c.getParent();
        }
        android.util.Log.i("TVMouse", "click at " + cx + "," + cy + " nodeOk=" + ok + " suReady=" + suReady
                + " clickable=" + (candClick != null) + " any=" + (candAny != null));
        if (!ok) {
            ok = tapBridge(cx, cy);
            if (!ok) tapSu(cx, cy);
        }
        flash(ok);
    }

    /**
     * Real touch injection through the dsh-tv-touch virtual touchscreen.
     * The daemon (tvctl-touch) owns the uinput node and reads absolute taps from
     * /sdcard/touch.cmd, so this works for WebView and custom drawn surfaces
     * where AccessibilityNodeInfo clicks are useless.
     */
    private boolean tapBridge(int px, int py) {
        try {
            File f = new File("/sdcard/touch.cmd");
            FileOutputStream fo = new FileOutputStream(f, false);
            fo.write(("tap " + px + " " + py + "\n").getBytes("UTF-8"));
            fo.flush();
            fo.getFD().sync();
            fo.close();
            return true;
        } catch (Throwable t) {
            android.util.Log.w("TVMouse", "tapBridge failed: " + t);
            return false;
        }
    }

    private void flash(final boolean ok) {
        try {
            GradientDrawable dg = new GradientDrawable();
            dg.setShape(GradientDrawable.OVAL);
            dg.setColor(ok ? 0x99FFFFFF : 0x99FF5252);
            dg.setStroke(hlStroke, ok ? 0xFF00E5FF : 0xFFFF5252);
            dot.setBackgroundDrawable(dg);
            h.postDelayed(new Runnable() {
                public void run() {
                    if (!active) return;
                    GradientDrawable back = new GradientDrawable();
                    back.setShape(GradientDrawable.OVAL);
                    back.setColor(0x55000000);
                    back.setStroke(hlStroke, 0xFFFFFFFF);
                    try {
                        dot.setBackgroundDrawable(back);
                    } catch (Throwable t) {
                        /* ignore */
                    }
                }
            }, 110);
        } catch (Throwable t) {
            /* ignore */
        }
    }

    /** Fills candClick / candAny for the point. */
    private void nodeAt(int px, int py) {
        candClick = null;
        candClickArea = Integer.MAX_VALUE;
        candAny = null;
        candAnyArea = Integer.MAX_VALUE;

        List<AccessibilityNodeInfo> roots = new ArrayList<AccessibilityNodeInfo>();
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                List<AccessibilityWindowInfo> ws = getWindows();
                if (ws != null) {
                    for (int i = 0; i < ws.size(); i++) {
                        AccessibilityNodeInfo r = ws.get(i).getRoot();
                        if (r != null) roots.add(r);
                    }
                }
            } catch (Throwable t) {
                /* ignore */
            }
        }
        if (roots.isEmpty()) {
            try {
                AccessibilityNodeInfo r = getRootInActiveWindow();
                if (r != null) roots.add(r);
            } catch (Throwable t) {
                /* ignore */
            }
        }
        Rect box = new Rect(px - 6, py - 6, px + 6, py + 6);
        for (int i = 0; i < roots.size(); i++) walk(roots.get(i), box, 0);
    }

    private void walk(AccessibilityNodeInfo n, Rect box, int depth) {
        if (n == null || depth > 60) return;
        Rect r = new Rect();
        try {
            n.getBoundsInScreen(r);
        } catch (Throwable t) {
            return;
        }
        if (!Rect.intersects(r, box)) return;

        int area = r.width() * r.height();
        if (area > 0) {
            boolean hit = r.contains(box.centerX(), box.centerY());
            if (hit) {
                if (n.isClickable() && area <= candClickArea) {
                    candClick = n;
                    candClickArea = area;
                }
                boolean vis;
                try {
                    vis = n.isVisibleToUser();
                } catch (Throwable t) {
                    vis = true;
                }
                if (vis && area <= candAnyArea) {
                    candAny = n;
                    candAnyArea = area;
                }
            }
        }
        int cc;
        try {
            cc = n.getChildCount();
        } catch (Throwable t) {
            return;
        }
        for (int i = 0; i < cc; i++) {
            AccessibilityNodeInfo ch;
            try {
                ch = n.getChild(i);
            } catch (Throwable t) {
                continue;
            }
            walk(ch, box, depth + 1);
        }
    }

    // ----------------------------------------------------------------- su click

    private void detectSu() {
        new Thread(new Runnable() {
            public void run() {
                String[] shells = {"su", "/system/xbin/su", "/system/bin/su", "/su/bin/su"};
                for (int i = 0; i < shells.length; i++) {
                    try {
                        Process p = Runtime.getRuntime().exec(new String[]{shells[i], "-c", "id"});
                        BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                        String line = br.readLine();
                        p.waitFor();
                        if (line != null && line.contains("uid=0")) {
                            suReady = true;
                            return;
                        }
                    } catch (Throwable t) {
                        /* try next */
                    }
                }
                suReady = false;
            }
        }).start();
    }

    private void tapSu(final int px, final int py) {
        if (!suReady) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    Process p = Runtime.getRuntime().exec(
                            new String[]{"su", "-c", "input tap " + px + " " + py});
                    p.waitFor();
                } catch (Throwable t) {
                    /* ignore */
                }
            }
        }).start();
    }
}
