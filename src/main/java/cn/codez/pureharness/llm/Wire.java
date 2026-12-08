package cn.codez.pureharness.llm;

import java.util.List;
import java.util.Map;

/**
 * 报文 Map 的取值小工具。
 * 等 Step 3 的 Json 写好后，把这三个方法搬进 Json，本类删掉。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-07
 */
public final class Wire {

    private Wire() {
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> asObj(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> asList(Object value) {
        return value instanceof List ? (List<Object>) value : null;
    }

    static String str(Map<String, Object> map, String key) {
        if (map == null) {
            return null;
        }
        Object value = map.get(key);
        return value instanceof String s ? s : null;
    }

    static long num(Map<String, Object> map, String key, long fallback) {
        if (map == null) {
            return fallback;
        }

        Object value = map.get(key);
        return value instanceof Number n ? n.longValue() : fallback;
    }
}
