package cn.codez.pureharness.mcp;

import java.util.Map;

/**
 * MCP 传输层。只负责“把一条 JSON-RPC 消息发出去”和“把收到的消息交上来”。
 * <p>
 * 数据层（请求 id、超时、pending future、通知分发）全在 {@link McpClient}，
 * 这样 stdio 和 HTTP 两个实现只需要关心各自的管道。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public interface McpTransport extends AutoCloseable {

    /** 建立管道。stdio 在这里起子进程；HTTP 只记下 sink。 */
    void connect(MessageSink sink) throws Exception;

    /** 发一条 JSON-RPC 消息（请求或通知）。 */
    void send(Map<String, Object> message) throws Exception;

    /** HTTP 初始化后把版本写进后续请求头；stdio 不需要。 */
    default void setProtocolVersion(String version) {
    }

    /** HTTP 可以开一条后台 SSE 流接收服务器通知；stdio 不需要。 */
    default void openEventStream() {
    }

    @Override
    void close();

    /** 收到一条完整的 JSON-RPC 消息（可能是响应、通知或服务器发来的请求）。 */
    interface MessageSink {
        void onMessage(Map<String, Object> message);
    }
}
