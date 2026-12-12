package cn.codez.pureharness.mcp;

/**
 * MCP 工具的对外命名。
 * <p>
 * 统一加 {@code mcp__<server>__<tool>} 前缀，原因有三个：
 * <ul>
 *   <li>不同 server 可能有同名工具（都叫 search），不加前缀直接撞</li>
 *   <li>模型和日志一眼能看出这是外部工具</li>
 *   <li>启停/刷新时能按前缀精确清理</li>
 * </ul>
 * OpenAI 的 function name 上限是 64 字符，超了就用短哈希兜底。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class McpNames {

    private McpNames() {
    }

    public static String exposed(String server, String tool) {
        String name = "mcp__" + sanitize(server) + "__" + sanitize(tool);
        if (name.length() <= 64) {
            return name;
        }
        String hash = Integer.toHexString(name.hashCode());
        return name.substring(0, 64 - hash.length() - 1) + "_" + hash;
    }

    private static String sanitize(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.replaceAll("[^a-zA-Z0-9_-]", "_");
    }
}
