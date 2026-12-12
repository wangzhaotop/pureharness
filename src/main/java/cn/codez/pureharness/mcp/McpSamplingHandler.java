package cn.codez.pureharness.mcp;

import java.util.Map;

/**
 * MCP sampling：server 反过来请 Host 跑一次模型。
 * <p>
 * 这是 MCP 里唯一让外部 server 花用户 token 的能力。默认关闭，
 * 必须在 {@code mcp.json} 的 server 配置里显式写 {@code "sampling": true}
 * 才会生效——不写就返回 method not found。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public interface McpSamplingHandler {

    /**
     * @param serverName 发起请求的 server
     * @param params     MCP 的 sampling/createMessage 参数：messages、systemPrompt、maxTokens...
     * @return 模型生成的文本
     */
    String createMessage(String serverName, Map<String, Object> params) throws Exception;
}
