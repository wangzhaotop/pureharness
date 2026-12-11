package cn.codez.pureharness.core;

import java.util.Map;

/**
 * 工具参数的取值小工具。
 * <p>
 * 模型给的参数是 {@code Map<String, Object>}，里面可能是 String、Integer、Double，
 * 也可能压根没有。每个工具都写一遍 instanceof 太啰嗦，统一收在这儿。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class Args {

    private Args() {
    }

    /** 必填字符串。缺失就抛，错误信息会被回填给模型让它改。 */
    public static String require(Map<String, Object> args, String key) {
        String value = str(args, key, null);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少必填参数：" + key);
        }
        return value;
    }

    public static String str(Map<String, Object> args, String key, String fallback) {
        Object value = args == null ? null : args.get(key);
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? fallback : text;
    }

    /** 取整数。模型有时会给 "20" 这种字符串，也认。 */
    public static int integer(Map<String, Object> args, String key, int fallback) {
        Object value = args == null ? null : args.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.strip());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    public static boolean bool(Map<String, Object> args, String key, boolean fallback) {
        Object value = args == null ? null : args.get(key);
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text.strip());
        }
        return fallback;
    }
}
