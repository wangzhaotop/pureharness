package cn.codez.pureharness.llm;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * Server-Sent Events 的最小读取器。
 * <p>
 * SSE 长这样——一个长连接，服务端不断往下推文本行：
 * <pre>
 * data: {"choices":[{"delta":{"content":"你"}}]}
 * (空行)
 * data: {"choices":[{"delta":{"content":"好"}}]}
 * (空行)
 * data: [DONE]
 * </pre>
 * <p>
 * 这个类只干一件事：把 {@code data:} 后面的载荷抠出来交给你。
 * 空行（事件分隔）、{@code :} 开头的行（注释/心跳）、{@code event:} / {@code id:} / {@code retry:}
 * 全部跳过——OpenAI 协议用不到它们。
 * <p>
 * 故意不解析 JSON：载荷原样交出去。因为 {@code [DONE]} 不是 JSON，
 * 而且上层需要看到原始文本才能打 trace。
 * <p>
 * 惰性：不调 {@code next()} 就不读网络。所以 for 循环是边收边处理，不是先收完再遍历。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-09
 */
public final class SseStream implements Iterable<String>, AutoCloseable {

    private final BufferedReader reader;

    SseStream(InputStream in) {
        this.reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    }

    @Override
    public Iterator<String> iterator() {
        return new Iterator<>() {

            /** 已经读到、但还没交出去的那条载荷。 */
            private String next;

            /** 流结束了。 */
            private boolean finished;

            // 实例初始化块：构造时先预读一条，这样 hasNext() 才有东西可判断
            {
                advance();
            }

            /** 往后读，直到找到下一条 data 载荷，或者流结束。 */
            private void advance() {
                try {
                    String line;
                    /**
                     * 这里为什么需要读取一行
                     * 因为这要不会因为tcp协议中的半包而拆包
                     */
                    while ((line = reader.readLine()) != null) {
                        /**
                         * 流的格式是这样的
                         * data: {"choices":[{"delta":{"content":"能"}}]}\n\n
                         */
                        if (line.isEmpty() || line.startsWith(":")) {
                            continue;   // 空行 = 事件边界；冒号开头 = 注释/心跳
                        }
                        if (line.startsWith("data:")) {
                            String data = line.substring("data:".length());
                            // 规范说冒号后可以有一个可选空格，实际服务端都会加
                            if (data.startsWith(" ")) {
                                data = data.substring(1);
                            }
                            next = data;
                            return;
                        }
                        // event: / id: / retry: —— OpenAI 协议不用，跳过
                    }
                    finished = true;
                } catch (IOException e) {
                    throw new LlmException(-1, null, "读取流式响应失败：" + e.getMessage(), e);
                }
            }

            @Override
            public boolean hasNext() {
                return !finished && next != null;
            }

            @Override
            public String next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                String current = next;
                next = null;
                advance();
                return current;
            }
        };
    }

    @Override
    public void close() {
        try {
            reader.close();
        } catch (IOException ignored) {
            // 关流失败没什么可做的，也不该掩盖业务异常
        }
    }
}
