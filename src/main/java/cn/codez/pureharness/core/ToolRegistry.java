package cn.codez.pureharness.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具注册表。两件事：把工具转成报文里的 {@code tools} 数组，以及按名字执行工具。
 * <p>
 * 用 {@link LinkedHashMap} 保注册顺序——报文里工具的顺序稳定，日志才好对比。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class ToolRegistry {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final Map<String, Tool> tools = new LinkedHashMap<>();

    /**
     * schemas() 的缓存。
     * <p>
     * 工具清单在会话内是固定的，没必要每轮重建。更重要的是：<b>只构建一次，
     * 序列化出来的字节就一定完全一致</b>——这是命中服务端 prompt cache 的前提。
     * <p>
     * 注册新工具时置空，下次调用重新构建。追加在末尾，前面的顺序不受影响，
     * 已缓存的前缀照样命中。
     */
    private List<Map<String, Object>> cachedSchemas;

    public ToolRegistry register(Tool tool) {
        tools.put(tool.name(), tool);
        cachedSchemas = null;   // 工具变了，缓存失效
        return this;
    }

    public Tool get(String name) {
        return tools.get(name);
    }

    public Collection<Tool> all() {
        return tools.values();
    }

    /**
     * 转成请求体里的 {@code tools} 字段。
     * <p>
     * 每轮请求都要重新带一次——工具清单不是会话状态，是**每次请求**的一部分。
     */
    public List<Map<String, Object>> schemas() {
        if (cachedSchemas == null) {
            cachedSchemas = buildSchemas();
        }
        return cachedSchemas;
    }

    private List<Map<String, Object>> buildSchemas() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Tool tool : tools.values()) {
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", tool.name());
            function.put("description", tool.description());
            function.put("parameters", tool.parameters());

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type", "function");
            entry.put("function", function);
            result.add(entry);
        }
        return result;
    }

    /**
     * 执行一个工具。
     * <p>
     * <b>任何失败都变成一段字符串返回，绝不抛异常。</b>这是整个设计里最反直觉、
     * 也最重要的一条：
     * <ul>
     *   <li>工具不存在 → "没有名为 x 的工具，可用的是 a, b"</li>
     *   <li>参数不是合法 JSON → "参数不是合法 JSON"</li>
     *   <li>工具内部抛异常 → "错误：文件不存在"</li>
     * </ul>
     * 这些字符串会作为 {@code role: "tool"} 消息回填给模型，模型看到之后会**自己改**——
     * 换个工具名、修一下参数、或者老实告诉用户做不到。
     * <p>
     * 如果你在这里抛异常，整个 AgentLoop 就断了，模型连"我搞错了"的机会都没有。
     * <b>错误也是环境反馈。</b>
     */
    public String execute(String name, String argumentsJson) {
        Tool tool = tools.get(name);
        if (tool == null) {
            return "错误：不存在名为 " + name + " 的工具。可用工具：" + String.join(", ", tools.keySet());
        }

        Map<String, Object> arguments;
        try {
            arguments = (argumentsJson == null || argumentsJson.isBlank())
                    ? Map.of()
                    : MAPPER.readValue(argumentsJson, MAP_TYPE);
        } catch (Exception e) {
            return "错误：参数不是合法 JSON —— " + argumentsJson;
        }

        try {
            String result = tool.execute(arguments);
            return result == null ? "（工具没有返回内容）" : result;
        } catch (Exception e) {
            return "错误：" + e.getMessage();
        }
    }
}
