package cn.codez.pureharness.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 参数 JSON Schema 的构造器。
 * <p>
 * 手写这坨 Map 太容易错——少个 {@code "type": "object"}，模型就不知道该怎么传参；
 * 漏了 {@code required}，模型会把必填项当可选项。所以抽个链式构造器：
 * <pre>
 * Schema.object()
 *         .string("city", "城市名，例如 北京", true)
 *         .integer("days", "查未来几天", false)
 *         .build();
 * </pre>
 * 产出的就是 OpenAI 要的 {@code parameters} 字段。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class Schema {

    private final Map<String, Object> properties = new LinkedHashMap<>();
    private final List<String> required = new ArrayList<>();

    private Schema() {
    }

    public static Schema object() {
        return new Schema();
    }

    public Schema string(String name, String description, boolean isRequired) {
        return add(name, "string", description, isRequired);
    }

    public Schema integer(String name, String description, boolean isRequired) {
        return add(name, "integer", description, isRequired);
    }

    public Schema number(String name, String description, boolean isRequired) {
        return add(name, "number", description, isRequired);
    }

    public Schema bool(String name, String description, boolean isRequired) {
        return add(name, "boolean", description, isRequired);
    }

    /** 原样塞一个 JSON Schema 片段，用于 object/array 这类复杂参数。 */
    public Schema raw(String name, Map<String, Object> schema, boolean isRequired) {
        properties.put(name, schema);
        if (isRequired) {
            required.add(name);
        }
        return this;
    }

    private Schema add(String name, String type, String description, boolean isRequired) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", type);
        property.put("description", description);
        properties.put(name, property);
        if (isRequired) {
            required.add(name);
        }
        return this;
    }

    /** 产出 JSON Schema。 */
    public Map<String, Object> build() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }
}
