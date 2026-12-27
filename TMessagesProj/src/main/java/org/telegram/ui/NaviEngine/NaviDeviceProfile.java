package org.telegram.ui.NaviEngine;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.SharedConfig;

public final class NaviDeviceProfile {

    public enum Tier {
        FULL,
        STANDARD_LITE,
        ULTRA_LITE
    }

    private static final long FOUR_GB_BYTES = 4500L * 1024L * 1024L;
    private static final String PREF_APPLIED_KEY = "navi_device_profile_applied_v6";

    private NaviDeviceProfile() {
    }

    public static long getTotalRamBytes(Context context) {
        try {
            Context ctx = context != null ? context.getApplicationContext() : ApplicationLoader.applicationContext;
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                return mi.totalMem;
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    public static Tier detect(Context context) {
        if (!BuildConfig.IS_LITE) {
            return Tier.FULL;
        }
        long totalMem = getTotalRamBytes(context);
        if (totalMem > 0L && totalMem <= FOUR_GB_BYTES) {
            return Tier.ULTRA_LITE;
        }
        return Tier.STANDARD_LITE;
    }

    public static boolean isFts5Allowed(Context context) {
        return BuildConfig.ENABLE_FTS5 && detect(context) == Tier.FULL;
    }

    public static void applyIfNeeded(Context context) {
        try {
            Context ctx = context != null ? context.getApplicationContext() : ApplicationLoader.applicationContext;
            SharedPreferences prefs = ctx.getSharedPreferences(NaviConfig.PREFS_NAME, Context.MODE_PRIVATE);
            if (prefs.getBoolean(PREF_APPLIED_KEY, false)) {
                return;
            }
            Tier tier = detect(ctx);
            if (tier == Tier.ULTRA_LITE) {
                NaviConfig.setNicegramBottomBar(false);
                try {
                    SharedConfig.setAnimationsEnabled(false);
                } catch (Throwable ignored) {
                }
            } else if (tier == Tier.STANDARD_LITE) {
                NaviConfig.setNicegramBottomBar(false);
            }
            prefs.edit().putBoolean(PREF_APPLIED_KEY, true).apply();
        } catch (Throwable ignored) {
        }
    }
}
