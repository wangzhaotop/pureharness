package cn.codez.pureharness.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * stdio 传输：把 MCP Server 作为一个本地子进程拉起来。
 * <p>
 * <b>协议约定</b>：stdout 只能走 JSON-RPC，每行一条完整消息；日志必须写 stderr。
 * 读到非 JSON 行时跳过并打到我们的 stderr，不能当成协议错误——很多 server
 * 会在启动时打 banner，直接崩会误伤。
 * <p>
 * <b>为什么必须抽干 stderr</b>：子进程的 stderr 也是管道。如果没人读，缓冲区
 * 几十 KB 就满了，子进程写日志时会被阻塞，表现为“MCP 忽然不响应了”。所以
 * 单独起一个 daemon 线程把 stderr 读完。
 * <p>
 * <b>不走 shell</b>：{@link ProcessBuilder} 直接收 command + args，配置里写什么
 * 就执行什么，不会把 {@code ; rm -rf ~} 当命令解释。MCP server 的命令应该来自
 * 用户可编辑的配置文件，绝不能让模型自己传。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class StdioTransport implements McpTransport {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final McpServerConfig config;
    private Process process;
    private BufferedWriter writer;
    private Thread stdoutThread;
    private Thread stderrThread;
    private volatile boolean closed;

    public StdioTransport(McpServerConfig config) {
        this.config = config;
    }

    @Override
    public void connect(MessageSink sink) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(commandLine());
        builder.redirectErrorStream(false);
        if (config.workingDir() != null) {
            builder.directory(config.workingDir().toFile());
        }
        if (config.env() != null) {
            builder.environment().putAll(config.env());
        }

        process = builder.start();
        writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));

        stdoutThread = new Thread(() -> readStdout(sink), "mcp-" + config.name() + "-stdout");
        stdoutThread.setDaemon(true);
        stdoutThread.start();

        stderrThread = new Thread(this::readStderr, "mcp-" + config.name() + "-stderr");
        stderrThread.setDaemon(true);
        stderrThread.start();
    }

    private java.util.List<String> commandLine() {
        java.util.List<String> line = new java.util.ArrayList<>();
        if (config.command() == null || config.command().isBlank()) {
            throw new IllegalArgumentException("MCP server " + config.name() + " 没有配置 command");
        }
        line.add(config.command());
        if (config.args() != null) {
            line.addAll(config.args());
        }
        return line;
    }

    private void readStdout(MessageSink sink) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (!closed && (line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    sink.onMessage(MAPPER.readValue(line, MAP_TYPE));
                } catch (Exception e) {
                    // 不是协议消息（banner/日志误打到 stdout），跳过，别把连接搞崩
                    System.err.println("[mcp:" + config.name() + "] 非 JSON 输出：" + clip(line));
                }
            }
        } catch (IOException e) {
            if (!closed) {
                System.err.println("[mcp:" + config.name() + "] stdout 读取结束：" + e.getMessage());
            }
        }
    }

    private void readStderr() {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                System.err.println("[mcp:" + config.name() + "] " + line);
            }
        } catch (IOException ignored) {
            // 进程结束时管道关闭，正常
        }
    }

    @Override
    public synchronized void send(Map<String, Object> message) throws IOException {
        if (closed || process == null || !process.isAlive()) {
            throw new IOException("MCP server " + config.name() + " 进程已退出");
        }
        writer.write(MAPPER.writeValueAsString(message));
        writer.newLine();
        writer.flush();
    }

    @Override
    public synchronized void close() {
        closed = true;
        try {
            if (writer != null) {
                writer.close();
            }
        } catch (IOException ignored) {
        }
        if (process != null) {
            try {
                if (!process.waitFor(300, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    process.destroy();
                    if (!process.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        process.destroyForcibly();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
        if (stdoutThread != null) {
            stdoutThread.interrupt();
        }
        if (stderrThread != null) {
            stderrThread.interrupt();
        }
    }

    private static String clip(String text) {
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }
}
