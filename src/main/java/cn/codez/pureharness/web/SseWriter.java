package cn.codez.pureharness.web;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 一条 SSE 连接的写出器。事件格式是浏览器标准的：
 *
 * <pre>
 * event: tool.call
 * data: {"id":"...","name":"fs_read"}
 *
 * </pre>
 *
 * <b>为什么自己写而不是用框架</b>：协议就三行，JDK 自带 HttpServer 足够。
 * 这样 Web 适配层不引入 Spring/Tomcat，和这个项目"手搓协议"的气质一致。
 */
final class SseWriter implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final OutputStream out;
    private volatile boolean closed;

    SseWriter(OutputStream out) {
        this.out = out;
    }

    synchronized void send(String event, Object data) throws IOException {
        if (closed) {
            return;
        }
        String json = MAPPER.writeValueAsString(data);
        String frame = "event: " + event + "\n"
                + "data: " + json + "\n\n";
        out.write(frame.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    boolean closed() {
        return closed;
    }

    @Override
    public synchronized void close() {
        closed = true;
        try {
            out.close();
        } catch (IOException ignored) {
            // 客户端早就断了，关不掉也不影响服务端状态
        }
    }
}
