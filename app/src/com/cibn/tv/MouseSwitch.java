package com.cibn.tv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

/**
 * On/off logic for the pointer, including the accessibility-list juggling.
 *
 * This ROM only delivers filtered key events to one accessibility service; as
 * soon as a second key-filtering service (XGIMI voice, TV Click) is enabled the
 * pointer never sees the D-pad. So while the pointer is on we take the list by
 * ourselves, and when it goes off the previous services are put back exactly
 * as they were.
 */
public final class MouseSwitch {

    public static final String PREF = "mouse";
    public static final String K_ON = "active";
    /** Other services that were enabled while we took over the list. */
    public static final String K_PEERS = "peers";
    public static final String ACTION_CMD = "com.mouse.tv.CMD";
    public static final String EXTRA_ON = "on";

    private MouseSwitch() {
    }

    public static boolean isOn(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(K_ON, false);
    }

    private static String me(Context c) {
        return c.getPackageName() + "/" + MouseService.class.getName();
    }

    private static String currentList(Context c) {
        try {
            return Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isEnabled(Context c) {
        String s = currentList(c);
        return s != null && s.contains(me(c));
    }

    /** Everything currently enabled except us. */
    private static String others(Context c) {
        String cur = currentList(c);
        StringBuilder sb = new StringBuilder();
        if (cur == null) return "";
        String self = me(c);
        for (String part : cur.split(":")) {
            String p = part.trim();
            if (p.length() == 0) continue;
            if (p.equals(self)) continue;
            if (sb.indexOf(p) >= 0) continue;
            if (sb.length() > 0) sb.append(':');
            sb.append(p);
        }
        return sb.toString();
    }

    private static void writeList(Context c, String list) {
        Settings.Secure.putString(c.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list);
        Settings.Secure.putInt(c.getContentResolver(),
                Settings.Secure.ACCESSIBILITY_ENABLED, 1);
    }

    /** Persists the state and rewrites the accessibility list; no broadcast. */
    public static boolean syncList(Context c, boolean on) {
        SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putBoolean(K_ON, on).commit();
        try {
            String self = me(c);
            if (on) {
                String rest = others(c);
                if (rest.length() > 0) sp.edit().putString(K_PEERS, rest).commit();
                writeList(c, self);
            } else {
                String peers = sp.getString(K_PEERS, "");
                if (peers == null) peers = "";
                StringBuilder sb = new StringBuilder();
                for (String part : (peers + ":" + others(c)).split(":")) {
                    String p = part.trim();
                    if (p.length() == 0) continue;
                    if (p.equals(self)) continue;
                    if (sb.indexOf(p) >= 0) continue;
                    if (sb.length() > 0) sb.append(':');
                    sb.append(p);
                }
                if (sb.length() > 0) sb.append(':');
                sb.append(self);
                writeList(c, sb.toString());
            }
            return true;
        } catch (Throwable t) {
            android.util.Log.w("TVMouse", "syncList failed: " + t);
            return false;
        }
    }

    /** @return true when the accessibility service ends up enabled. */
    public static boolean apply(Context c, boolean on) {
        boolean ok = syncList(c, on);

        Intent i = new Intent(ACTION_CMD);
        i.setPackage(c.getPackageName());
        i.putExtra(EXTRA_ON, on);
        try {
            c.sendBroadcast(i);
        } catch (Throwable t) {
            /* ignore */
        }
        return ok && isEnabled(c);
    }

    /** Boot path: re-apply whatever state the user left behind. */
    public static boolean sync(Context c) {
        return apply(c, isOn(c));
    }
}
