package cn.codez.pureharness.mcp;

import cn.codez.pureharness.core.Risk;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 一个 MCP Server 的配置。
 * <p>
 * 对应 {@code mcp.json} 里 {@code mcpServers} 下的一项。两种传输：
 * <ul>
 *   <li><b>stdio</b>：本地子进程，配 {@code command + args + env + cwd}</li>
 *   <li><b>http</b>：远程服务，配 {@code url + headers}</li>
 * </ul>
 * 有 {@code url} 就按 HTTP 处理，否则按本地命令处理。配置里的 {@code ${VAR}}
 * 在 {@link McpManager} 解析时展开，避免把 API Key 写死在文件里。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public record McpServerConfig(
        String name,
        String transport,
        String command,
        List<String> args,
        Map<String, String> env,
        String url,
        Map<String, String> headers,
        Path workingDir,
        String risk,
        boolean enabled,
        String toolLoading,
        boolean sampling,
        OAuthConfig oauth
) {

    /** 工具多的时候用 lazy：只暴露 list_tools / describe_tool / call_tool。 */
    public boolean lazyTools() {
        return "lazy".equalsIgnoreCase(toolLoading);
    }

    public boolean isHttp() {
        return "http".equalsIgnoreCase(transport)
                || "streamable-http".equalsIgnoreCase(transport)
                || (url != null && !url.isBlank());
    }

    /** 服务器级默认风险：MCP 工具统一按这个走。默认 MEDIUM。 */
    public Risk riskLevel() {
        if (risk == null) {
            return Risk.MEDIUM;
        }
        return switch (risk.toLowerCase(Locale.ROOT)) {
            case "low" -> Risk.LOW;
            case "high" -> Risk.HIGH;
            default -> Risk.MEDIUM;
        };
    }
}
