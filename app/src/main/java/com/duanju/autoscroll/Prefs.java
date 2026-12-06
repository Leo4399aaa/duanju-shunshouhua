package com.duanju.autoscroll;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Tiny preferences store. No third-party deps. */
public final class Prefs {

    public static final String DEFAULT_PACKAGE = "com.phoenix.read";

    private static final String FILE = "duanju";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_WHITELIST = "whitelist";
    private static final String KEY_COUNT = "action_count";

    private Prefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context c) {
        return sp(c).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context c, boolean enabled) {
        sp(c).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static Set<String> getWhitelist(Context c) {
        Set<String> def = new HashSet<>(Arrays.asList(DEFAULT_PACKAGE));
        Set<String> stored = sp(c).getStringSet(KEY_WHITELIST, def);
        return stored == null ? def : new HashSet<>(stored);
    }

    public static void setWhitelist(Context c, Set<String> packages) {
        sp(c).edit().putStringSet(KEY_WHITELIST, new HashSet<>(packages)).apply();
    }

    public static boolean isAllowed(Context c, String pkg) {
        return pkg != null && getWhitelist(c).contains(pkg);
    }

    public static int getActionCount(Context c) {
        return sp(c).getInt(KEY_COUNT, 0);
    }

    public static void bumpActionCount(Context c) {
        sp(c).edit().putInt(KEY_COUNT, getActionCount(c) + 1).apply();
    }
}
