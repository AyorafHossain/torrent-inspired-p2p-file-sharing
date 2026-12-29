package com.ds.torrent.common;

import java.util.Map;

/**
 * Null-safe readers for values inside parsed JSON maps.
 */
public final class MapUtil {

    private MapUtil() {
    }

    public static String str(Map<String, Object> m, String key, String def) {
        Object v = m == null ? null : m.get(key);
        return v == null ? def : String.valueOf(v);
    }

    public static long lng(Map<String, Object> m, String key, long def) {
        Object v = m == null ? null : m.get(key);
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    public static double dbl(Map<String, Object> m, String key, double def) {
        Object v = m == null ? null : m.get(key);
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        return def;
    }

    public static boolean bool(Map<String, Object> m, String key, boolean def) {
        Object v = m == null ? null : m.get(key);
        return v instanceof Boolean b ? b : def;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Map<String, Object> m, String key) {
        Object v = m == null ? null : m.get(key);
        return v instanceof Map<?, ?> ? (Map<String, Object>) v : null;
    }
}
