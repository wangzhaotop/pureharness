package cn.codez.pureharness.web;

import cn.codez.pureharness.core.SessionStore;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ModelConfig;

/**
 * Web 工作台入口。
 *
 * <pre>
 * mvn -q compile exec:java -Pweb
 * # 打开 http://localhost:7860
 * </pre>
 *
 * 端口可以用 {@code PUREHARNESS_WEB_PORT} 或 {@code -Dpureharness.web.port=...} 改。
 */
public final class WebMain {

    private WebMain() {
    }

    public static void main(String[] args) throws Exception {
        int port = port();
        ChatModel model = ModelConfig.create();
        WebServer server = new WebServer(port, model, new SessionStore(), Workspace.currentDir());
        server.start();

        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "pureharness-web-shutdown"));

        System.out.println("pureharness web —— 手搓 Agent 的 Web 工作台");
        System.out.println("地址：http://localhost:" + server.port());
        System.out.println("模型：" + ModelConfig.describe());
        System.out.println("上下文窗口：" + String.format("%,d", ModelConfig.contextWindow())
                + " tokens（压缩阈值 " + String.format("%,d", ModelConfig.compactThreshold()) + "）");
        System.out.println("工作区：" + Workspace.currentDir().root());
        System.out.println("审批：确认 / 自主 / 完全（输入台左下角切换）；主题在会话栏底部切换");
        System.out.println("按 Ctrl+C 退出");
    }

    private static int port() {
        String raw = System.getProperty("pureharness.web.port");
        if (raw == null || raw.isBlank()) {
            raw = System.getenv("PUREHARNESS_WEB_PORT");
        }
        if (raw == null || raw.isBlank()) {
            return 7860;
        }
        try {
            return Integer.parseInt(raw.strip());
        } catch (NumberFormatException e) {
            return 7860;
        }
    }
}
