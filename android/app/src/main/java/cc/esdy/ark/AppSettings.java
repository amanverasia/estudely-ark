package cc.esdy.ark;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/** Reader and appearance settings, kept with the library's other choices. */
final class AppSettings {
    static final String SYSTEM = "system", LIGHT = "light", DARK = "dark";
    static final int[] TEXT_ZOOMS = {85, 100, 125, 150};

    private AppSettings() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("library", Context.MODE_PRIVATE);
    }

    static String theme(Context c) { return prefs(c).getString("theme", SYSTEM); }
    static void setTheme(Context c, String theme) {
        synchronized (ReadingHistory.class) { prefs(c).edit().putString("theme", theme).apply(); }
    }

    static int textZoom(Context c) { return prefs(c).getInt("textZoom", 100); }
    static void setTextZoom(Context c, int zoom) {
        synchronized (ReadingHistory.class) { prefs(c).edit().putInt("textZoom", zoom).apply(); }
    }

    static boolean dht(Context c) { return prefs(c).getBoolean("dht", true); }
    static void setDht(Context c, boolean enabled) { prefs(c).edit().putBoolean("dht", enabled).apply(); }

    /** UI and workers use the same choices and defaults, including after restoring old preferences. */
    enum Limit {
        SEED_WINDOW("seedWindow", 0, 0, 1, 2),
        SEED_MINUTES("seedMinutes", 9, 3, 6, 9),
        PDF_CACHE_MIB("pdfCacheMiB", 48, 8, 16, 32, 48),
        LIBRARY_RESULTS("libraryResults", 80, 20, 40, 80, 120),
        ARCHIVE_RESULTS("archiveResults", 25, 10, 25, 50, 100);

        final String key;
        final int fallback;
        final int[] choices;

        Limit(String key, int fallback, int... choices) {
            this.key = key;
            this.fallback = fallback;
            this.choices = choices;
        }

        int get(Context c) {
            int value = prefs(c).getInt(key, fallback);
            for (int choice : choices) if (choice == value) return value;
            return fallback;
        }

        void select(Context c, int index) {
            synchronized (ReadingHistory.class) { prefs(c).edit().putInt(key, choices[index]).apply(); }
        }
    }

    static boolean inSeedWindow(int window, int hour) {
        boolean night = hour >= 22 || hour < 6;
        return window == 0 || (window == 1 && night) || (window == 2 && !night);
    }

    static boolean validPort(int port) { return port == 0 || (port >= 1024 && port <= 65535); }
    static int sharingPort(Context c) {
        int port = prefs(c).getInt("sharingPort", 0);
        return validPort(port) ? port : 0;
    }
    static void setSharingPort(Context c, int port) {
        if (!validPort(port)) throw new IllegalArgumentException("Invalid sharing port");
        prefs(c).edit().putInt("sharingPort", port).apply();
    }

    /** The context an activity should use: the system's light/dark choice unless the user picked one. */
    static Context apply(Context base) {
        String theme = theme(base);
        if (SYSTEM.equals(theme)) return base;
        // Override night mode only. Copying all fields pins the original width and height on rotation.
        Configuration config = new Configuration();
        config.uiMode = DARK.equals(theme) ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        return base.createConfigurationContext(config);
    }
}
