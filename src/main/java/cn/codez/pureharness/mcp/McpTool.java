package cn.codez.pureharness.mcp;

import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Tool;

import java.util.Map;

/**
 * 把一个 MCP 工具包装成 pureharness 的 {@link Tool}。
 * <p>
 * 这是整个接入的关键——{@link cn.codez.pureharness.core.ToolRegistry} 里
 * 多了一个普通工具，模型根本分不出它是本地 Java 还是 MCP 转发的。
 * <p>
 * MCP 的 {@code inputSchema} 本身就是 JSON Schema，和 OpenAI function 的
 * {@code parameters} 结构一致，直接拿来用，不做转换。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class McpTool implements Tool {

    private final McpClient client;
    private final String serverName;
    private final McpClient.ToolInfo info;
    private final String exposedName;
    private final Risk risk;

    public McpTool(String serverName, McpClient client, McpClient.ToolInfo info, Risk risk) {
        this.serverName = serverName;
        this.client = client;
        this.info = info;
        this.exposedName = McpNames.exposed(serverName, info.name());
        this.risk = risk == null ? Risk.MEDIUM : risk;
    }

    @Override
    public String name() {
        return exposedName;
    }

    @Override
    public String description() {
        String desc = info.description() == null || info.description().isBlank()
                ? "（MCP server 没有提供描述）"
                : info.description();
        return "[MCP:" + serverName + "] " + desc;
    }

    @Override
    public Map<String, Object> parameters() {
        Map<String, Object> schema = info.inputSchema();
        return schema == null || schema.isEmpty()
                ? Map.of("type", "object", "properties", Map.of())
                : schema;
    }

    /**
     * MCP 工具默认 MEDIUM：我们不知道远端会做什么，可能是只读查询，也可能改数据。
     * 确认模式下会问一句；真想全自动，把 mcp.json 里的 risk 调成 low。
     */
    @Override
    public Risk risk(Map<String, Object> arguments) {
        return risk;
    }

    @Override
    public String execute(Map<String, Object> arguments) throws Exception {
        return client.callTool(info.name(), arguments);
    }
}
