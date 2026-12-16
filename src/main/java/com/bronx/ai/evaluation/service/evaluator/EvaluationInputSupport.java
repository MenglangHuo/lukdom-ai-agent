package com.bronx.ai.evaluation.service.evaluator;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shared typed field extractors for dataset {@code input} and {@code expected} maps.
 */
public final class EvaluationInputSupport {

    private EvaluationInputSupport() {}

    public static String requireString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing required evaluation field '" + key + "'");
        }
        return String.valueOf(value);
    }

    public static String optionalString(Map<String, Object> map, String key, String defaultValue) {
        Object value = map.get(key);
        return value == null ? defaultValue : String.valueOf(value);
    }

    public static boolean optionalBoolean(Map<String, Object> map, String key, boolean defaultValue) {
        Object value = map.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    public static int optionalInt(Map<String, Object> map, String key, int defaultValue) {
        Object value = map.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number num) {
            return num.intValue();
        }
        return Integer.parseInt(String.valueOf(value));
    }

    public static long optionalLong(Map<String, Object> map, String key, long defaultValue) {
        Object value = map.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number num) {
            return num.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    public static double optionalDouble(Map<String, Object> map, String key, double defaultValue) {
        Object value = map.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number num) {
            return num.doubleValue();
        }
        return Double.parseDouble(String.valueOf(value));
    }

    public static List<String> stringList(Map<String, Object> map, String key) {
        Object raw = map.get(key);
        if (!(raw instanceof List<?> items)) {
            return List.of();
        }
        List<String> out = new ArrayList<>(items.size());
        for (Object item : items) {
            if (item != null) {
                out.add(String.valueOf(item));
            }
        }
        return List.copyOf(out);
    }

    public static List<Integer> intList(Map<String, Object> map, String key) {
        Object raw = map.get(key);
        if (!(raw instanceof List<?> items)) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>(items.size());
        for (Object item : items) {
            if (item instanceof Number num) {
                out.add(num.intValue());
            } else if (item != null) {
                out.add(Integer.parseInt(String.valueOf(item)));
            }
        }
        return List.copyOf(out);
    }
}
