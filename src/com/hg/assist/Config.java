package com.hg.assist;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.HashMap;
import java.util.Map;

/** Optional on-device overrides; the module works with built-in defaults when absent. */
final class Config {
    private static final String PATH = "/sdcard/Download/HgAssist/hgassist.conf";
    private static final Map<String, String> VALUES = new HashMap<>();
    private static final long RELOAD_MS = 5_000L;
    private static volatile long lastLoad;

    private Config() {
    }

    static synchronized void reloadIfNeeded() {
        long now = System.currentTimeMillis();
        if (now - lastLoad < RELOAD_MS) return;
        lastLoad = now;
        Map<String, String> next = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(PATH))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int hash = line.indexOf('#');
                if (hash >= 0) line = line.substring(0, hash);
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if (!key.isEmpty()) next.put(key, value);
            }
        } catch (Throwable ignored) {
            // No config file is the normal case.
        }
        VALUES.clear();
        VALUES.putAll(next);
    }

    static String get(String key, String def) {
        reloadIfNeeded();
        String value = VALUES.get(key);
        return value == null || value.isEmpty() ? def : value;
    }

    static boolean bool(String key, boolean def) {
        String value = get(key, null);
        if (value == null) return def;
        return "1".equals(value) || "true".equalsIgnoreCase(value) || "yes".equalsIgnoreCase(value);
    }

    static long lng(String key, long def) {
        String value = get(key, null);
        if (value == null) return def;
        try {
            return Long.parseLong(value);
        } catch (Throwable t) {
            return def;
        }
    }

    static float flt(String key, float def) {
        String value = get(key, null);
        if (value == null) return def;
        try {
            return Float.parseFloat(value);
        } catch (Throwable t) {
            return def;
        }
    }
}
