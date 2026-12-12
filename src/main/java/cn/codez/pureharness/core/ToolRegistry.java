package cn.codez.pureharness.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    /** 人工审批器。为 null 表示不审批（危险工具直接执行）。 */
    private Approver approver;

    /** 审批档位。决定哪些风险等级会打扰用户。 */
    private ApprovalMode mode = ApprovalMode.CONFIRM_CHANGES;

    /** 用户选过"本次会话都批准"的工具，之后不再问。 */
    private final Set<String> alwaysAllowed = new HashSet<>();

    public ToolRegistry register(Tool tool) {
        tools.put(tool.name(), tool);
        cachedSchemas = null;   // 工具变了，缓存失效
        return this;
    }

    /** 摘掉一个工具。MCP 的 tools/list_changed 刷新时用得上。 */
    public ToolRegistry remove(String name) {
        tools.remove(name);
        cachedSchemas = null;
        alwaysAllowed.remove(name);
        return this;
    }

    /** 挂上审批器。之后按档位和风险等级决定要不要问。 */
    public ToolRegistry approver(Approver approver) {
        this.approver = approver;
        return this;
    }

    /**
     * 切换审批档位。
     * <ul>
     *   <li>{@link ApprovalMode#CONFIRM_CHANGES} —— 非只读操作都问</li>
     *   <li>{@link ApprovalMode#AUTO} —— 只问 {@link Risk#HIGH}（写文件）</li>
     *   <li>{@link ApprovalMode#FULL_ACCESS} —— 不问</li>
     * </ul>
     */
    public ToolRegistry mode(ApprovalMode mode) {
        this.mode = mode == null ? ApprovalMode.CONFIRM_CHANGES : mode;
        return this;
    }

    public ApprovalMode mode() {
        return mode;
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

        // ===== 人工审批 =====
        // 放在参数解析之后：审批的人要看得到参数才知道该不该批
        if (approver != null && mode.shouldAsk(tool.risk(arguments)) && !alwaysAllowed.contains(name)) {
            Approver.Decision decision = approver.approve(tool, arguments);
            if (decision == Approver.Decision.DENY) {
                // 拒绝不抛异常——回一段话，让模型知道"这条路走不通"
                return "用户拒绝了 " + name + " 的执行。不要重试同样的操作——"
                        + "换个方案，或者直接告诉用户你需要什么。";
            }
            if (decision == Approver.Decision.ALWAYS) {
                alwaysAllowed.add(name);
            }
        }

        try {
            String result = tool.execute(arguments);
            return result == null ? "（工具没有返回内容）" : result;
        } catch (Exception e) {
            return "错误：" + e.getMessage();
        }
    }
}
