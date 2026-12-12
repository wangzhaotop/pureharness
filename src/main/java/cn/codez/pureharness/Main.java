package cn.codez.pureharness;

import cn.codez.pureharness.core.AgentLoop;
import cn.codez.pureharness.core.ApprovalMode;
import cn.codez.pureharness.core.Approver;
import cn.codez.pureharness.core.Compactor;
import cn.codez.pureharness.core.ContextReport;
import cn.codez.pureharness.core.LoopListener;
import cn.codez.pureharness.core.Session;
import cn.codez.pureharness.core.SessionStore;
import cn.codez.pureharness.core.TokenEstimator;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.ToolRegistry;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.core.skills.Skill;
import cn.codez.pureharness.core.skills.SkillRegistry;
import cn.codez.pureharness.core.tools.CalculatorTool;
import cn.codez.pureharness.core.tools.FsEditTool;
import cn.codez.pureharness.core.tools.FsGlobTool;
import cn.codez.pureharness.core.tools.FsGrepTool;
import cn.codez.pureharness.core.tools.FsReadTool;
import cn.codez.pureharness.core.tools.FsWriteTool;
import cn.codez.pureharness.core.tools.GetTimeTool;
import cn.codez.pureharness.core.tools.RetryingTool;
import cn.codez.pureharness.core.tools.RunCommandTool;
import cn.codez.pureharness.core.tools.SubAgentTool;
import cn.codez.pureharness.core.tools.WebFetchTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.LlmException;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ModelConfig;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Trace;
import cn.codez.pureharness.mcp.McpManager;
import cn.codez.pureharness.mcp.ModelSamplingHandler;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Scanner;
import java.util.stream.Collectors;

/**
 * 命令行入口。一个能对话、能调工具、能记住上次聊到哪的完整 Agent。
 * <p>
 * 用法：
 * <pre>
 * mvn -q compile exec:java                      # Mock 模式，不联网
 * PUREHARNESS_API_KEY=sk-xxx mvn -q compile exec:java    # 接真模型
 * mvn -q compile exec:java -Dexec.args="--trace"         # 顺便打报文
 * </pre>
 * <p>
 * 以 {@code /} 开头的一律当命令处理，不当成用户消息——否则想聊
 * "这个路径 /new 是干嘛的"就没法问了。命令清单见 {@code /help}。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class Main {

    /**
     * 人格设定。
     * <p>
     * 它存在会话历史的第一条里，而不是每次启动往 history 里再塞一条——
     * 否则恢复会话时会出现两条 system，模型收到两份互相打架的规矩。
     */
    private static final String SYSTEM_PROMPT = """
            你是一个跑在命令行里的编程助手，能读写文件、搜索代码、执行只读命令。

            工作习惯：
            - 找东西先用 fs_glob / fs_grep 缩小范围，别一上来就读整个文件
            - 读文件用 offset/limit 分段，不要一次读完几千行
            - 需要算数或查时间时调用工具，不要心算或猜
            - 说不确定的事之前，先查证
            """;

    private Main() {
    }

    public static void main(String[] args) {
        Trace.enable(Arrays.asList(args).contains("--trace"));

        ChatModel model = ModelConfig.create();
        Workspace workspace = Workspace.currentDir();

        // 审批要读 stdin，所以 Scanner 在 main 里建一次，Shell 和审批器共用同一个。
        // 各建一个会互相抢输入。
        Scanner scanner = new Scanner(System.in);
        Approver approver = new CliApprover(scanner);

        // 技能：只加载 L1 元数据；正文由模型通过 skill_view 按需加载
        SkillRegistry skills = SkillRegistry.load(workspace.root().resolve("skills"));

        // MCP：工作区的 mcp.json 存在就连；一个 server 失败不影响其它工具。
        // 传 ModelSamplingHandler 让 server 能反向请求模型（仍需 server 配置 sampling: true）。
        McpManager mcp = McpManager.load(workspace.root().resolve("mcp.json"),
                new ModelSamplingHandler(model));

        ToolRegistry tools = new ToolRegistry()
                .approver(approver)
                .register(new GetTimeTool())
                .register(new CalculatorTool())
                .register(new FsReadTool(workspace))
                .register(new FsGlobTool(workspace))
                .register(new FsGrepTool(workspace))
                .register(new FsWriteTool(workspace))
                .register(new FsEditTool(workspace))
                // 只读网络工具才套重试：抓网页再试一次等价，写文件和跑命令不等价
                .register(new RetryingTool(new WebFetchTool()))
                .register(new RunCommandTool(workspace))
                // 子代理：独立上下文干活，只把结论带回来。它写文件同样要过审批
                .register(new SubAgentTool(model, workspace, 6, SUB_PRINTER)
                        .approver(approver)
                        .extraTools(() -> {
                            List<Tool> extra = new ArrayList<>(mcp.tools());
                            extra.addAll(skills.tools());
                            return extra;
                        }));

        skills.tools().forEach(tools::register);
        mcp.attach(tools);
        Runtime.getRuntime().addShutdownHook(new Thread(mcp::close, "pureharness-mcp-shutdown"));

        Compactor compactor = new Compactor(model,
                ModelConfig.compactThreshold(), ModelConfig.compactKeepRecent());

        AgentLoop agent = new AgentLoop(model, tools, 10,
                delta -> System.out.print(delta), PRINTER)
                // 推理模型的思考内容用灰色输出，跟正文区分开
                .onReasoning(delta -> System.out.print("\033[90m" + delta + "\033[0m"))
                .compactor(compactor);

        SessionStore store = new SessionStore();
        Session session = store.latest();
        boolean resumed = session != null;
        if (!resumed) {
            session = store.newSession();
        }
        ensureSystem(session, skills);
        bind(agent, session);

        printBanner(workspace, tools, session, resumed, mcp, skills);

        new Shell(store, agent, compactor, tools, mcp, skills, session, scanner).run();
    }

    /**
     * 保证会话第一条是 system。
     * <p>
     * 老会话文件可能是更早的版本存的（没有 system），补在最前面而不是追加到末尾——
     * system 出现在历史中间，部分网关会直接 400。
     */
    private static void ensureSystem(Session session, SkillRegistry skills) {
        List<Message> history = session.history();
        String system = SYSTEM_PROMPT + skills.promptSection();
        if (history.isEmpty()) {
            history.add(Message.system(system));
        } else if (!Message.SYSTEM.equals(history.get(0).role())) {
            history.add(0, Message.system(system));
        } else {
            // 老会话也要看到新技能清单；system 是稳定前缀，只在会话加载时换一次
            history.set(0, Message.system(system));
        }
    }

    /**
     * 把会话历史灌进 AgentLoop。
     * <p>
     * 必须 clear + addAll 到 {@code history()} 返回的那个 list 上：AgentLoop 内部持有的是
     * 这个 list 的引用，换一个 list 等于换掉了它的脑子（之后的对话就写进另一个 list 了）。
     */
    private static void bind(AgentLoop agent, Session session) {
        agent.history().clear();
        agent.history().addAll(session.history());
    }

    private static void printBanner(Workspace workspace, ToolRegistry tools,
                                    Session session, boolean resumed, McpManager mcp,
                                    SkillRegistry skills) {
        System.out.println("pureharness —— 手搓的 Agent Harness");
        System.out.println("模型：" + ModelConfig.describe());
        System.out.println("工作区：" + workspace.root());
        System.out.println("技能：" + (skills.isEmpty()
                ? "未加载（工作区放一个 skills/ 目录即可）"
                : skills.size() + " 个（" + skills.root() + "，/skills 查看）"));
        System.out.println("工具：" + tools.all().stream().map(Tool::name).collect(Collectors.joining(", ")));
        System.out.println("MCP：" + (mcp.configured()
                ? mcp.configPath() + "（/mcp 查看状态）"
                : "未配置（工作区放一个 mcp.json 即可）"));
        System.out.println("会话：" + session.id()
                + (resumed ? "（恢复 " + session.history().size() + " 条历史）" : "（新建）"));
        System.out.println("审批：" + tools.mode().label() + "（/mode 切换）");
        System.out.println("输入 exit 退出，/help 看命令"
                + (Trace.enabled() ? "（报文观察已开启）" : ""));
        System.out.println();
    }

    /** 把工具调用打到屏幕上——这是"执行全程可见"的最小实现。 */
    private static final LoopListener PRINTER = new LoopListener() {

        @Override
        public void onToolCall(ToolCall call) {
            System.out.println();
            System.out.println("  ⚙ 调用 " + call.name() + " " + call.arguments());
        }

        @Override
        public void onToolResult(ToolCall call, String result) {
            System.out.println("  ↩ " + result);
        }

        @Override
        public void onCompact(int before, int after) {
            System.out.println();
            System.out.println("  ⚠ 上下文压缩：" + before + " 条 → " + after + " 条");
        }

        @Override
        public void onCompactFailed(String reason) {
            System.out.println();
            System.out.println("  ⚠ 压缩失败，历史保持原样，下轮再试：" + reason);
        }

        @Override
        public void onTruncate(int before, int after) {
            System.out.println();
            System.out.println("  ⚠ 连续压缩失败，已强制截断：" + before + " 条 → " + after + " 条");
        }
    };

    /**
     * 命令行审批：危险工具执行前问一句。
     * <p>
     * 输入空行也当"批准"——回车就是同意，符合直觉。
     * 输入 {@code a} 表示"这个工具本次会话别再问了"，适合你信任它的场景。
     */
    private static final class CliApprover implements Approver {

        private final Scanner scanner;

        CliApprover(Scanner scanner) {
            this.scanner = scanner;
        }

        @Override
        public Decision approve(Tool tool, Map<String, Object> arguments) {
            System.out.println();
            System.out.println("  ⚠ 模型想执行 " + tool.name() + "：");
            arguments.forEach((key, value) -> {
                String text = String.valueOf(value);
                String shown = text.length() > 200 ? text.substring(0, 200) + "…" : text;
                System.out.println("      " + key + " = " + shown.replace("\n", " ⏎ "));
            });
            System.out.print("      [y] 批准  [n] 拒绝  [a] 本次会话都批准 " + tool.name() + " > ");

            if (!scanner.hasNextLine()) {
                return Decision.DENY;   // 输入断了（管道结束），当作拒绝
            }
            String answer = scanner.nextLine().strip().toLowerCase(Locale.ROOT);
            return switch (answer) {
                case "", "y", "yes" -> Decision.ALLOW;
                case "a", "always" -> Decision.ALWAYS;
                default -> Decision.DENY;
            };
        }
    }

    /** 子代理的输出缩进两层，跟主代理区分开。 */
    private static final LoopListener SUB_PRINTER = new LoopListener() {

        @Override
        public void onRound(int round, int historySize) {
            System.out.println();
            System.out.println("    ↳ 子代理第 " + round + " 轮");
        }

        @Override
        public void onToolCall(ToolCall call) {
            System.out.println("      ⚙ " + call.name() + " " + call.arguments());
        }

        @Override
        public void onToolResult(ToolCall call, String result) {
            String firstLine = result.lines().findFirst().orElse("");
            System.out.println("      ↩ " + (firstLine.length() > 80
                    ? firstLine.substring(0, 80) + "…" : firstLine));
        }

        @Override
        public void onTruncate(int before, int after) {
            System.out.println("      ⚠ 子代理历史被截断：" + before + " 条 → " + after + " 条");
        }
    };

    /**
     * 交互外壳。
     * <p>
     * "当前会话"是会变的（{@code /new}、{@code /use}），把它收成字段，
     * 免得每条命令都要传一堆参数、还得想办法把"换会话"的结果传回调用方。
     */
    private static final class Shell {

        private final SessionStore store;
        private final AgentLoop agent;
        private final Compactor compactor;
        private final ToolRegistry tools;
        private final McpManager mcp;
        private final SkillRegistry skills;
        private final Scanner scanner;
        private Session session;

        Shell(SessionStore store, AgentLoop agent, Compactor compactor, ToolRegistry tools,
              McpManager mcp, SkillRegistry skills, Session session, Scanner scanner) {
            this.store = store;
            this.agent = agent;
            this.compactor = compactor;
            this.tools = tools;
            this.mcp = mcp;
            this.skills = skills;
            this.session = session;
            this.scanner = scanner;
        }

        void run() {
            while (true) {
                System.out.print("你 > ");
                if (!scanner.hasNextLine()) {
                    break;
                }
                String line = scanner.nextLine().strip();
                if (line.isEmpty()) {
                    continue;
                }
                if ("exit".equalsIgnoreCase(line) || "quit".equalsIgnoreCase(line)) {
                    break;
                }
                if (line.startsWith("/")) {
                    command(line);
                    continue;
                }

                System.out.print("AI > ");
                try {
                    agent.run(line);
                    System.out.println();
                } catch (LlmException e) {
                    System.out.println();
                    System.out.println("[错误] " + e.getMessage());
                } finally {
                    // 每轮结束就落盘：崩溃、断网、直接关窗口，都不该把这次对话丢掉
                    save();
                }
            }
            save();
            System.out.println("再见。");
        }

        private void command(String line) {
            String[] parts = line.split("\\s+");
            switch (parts[0].toLowerCase(Locale.ROOT)) {
                case "/help" -> help();
                case "/new" -> newSession();
                case "/history" -> history();
                case "/compact" -> compact();
                case "/sessions" -> sessions();
                case "/use" -> use(parts);
                case "/mode" -> mode(parts);
                case "/mcp" -> mcp();
                case "/skills" -> skills();
                case "/context" -> context();
                case "/trace" -> trace(parts);
                default -> System.out.println("  不认识的命令：" + parts[0] + "。输入 /help 看看有哪些");
            }
        }

        private void newSession() {
            save();   // 切走之前先存，否则当前这段只活在内存里
            Session created = store.newSession();
            ensureSystem(created, skills);
            bind(agent, created);
            session = created;
            // 立刻落盘：这样 /sessions 里能看见它，下次启动 latest() 也能找到它
            save();
            System.out.println("  新会话：" + created.id() + "（历史已清空）");
        }

        private void history() {
            List<Message> messages = agent.history();
            System.out.println("  会话：" + session.id());
            System.out.println("  消息：" + messages.size() + " 条");
            System.out.println("  估算：" + TokenEstimator.estimate(messages) + " token"
                    + "（超过 " + ModelConfig.compactThreshold() + " 就自动压缩，"
                    + "保留最近 " + ModelConfig.compactKeepRecent() + " 条）");
        }

        private void compact() {
            List<Message> messages = agent.history();
            int before = messages.size();
            try {
                // 和 AgentLoop 里一个顺序：先算出来再替换，失败了历史一条都不动
                List<Message> compacted = compactor.compact(messages);
                messages.clear();
                messages.addAll(compacted);
                save();
                System.out.println("  压缩完成：" + before + " 条 → " + messages.size()
                        + " 条，估算 " + TokenEstimator.estimate(messages) + " token");
                if (before == messages.size()) {
                    System.out.println("  （条数没变：中间段本来就是空的，没什么可压的）");
                }
            } catch (Compactor.CompactionException e) {
                System.out.println("  压缩失败，历史保持原样：" + e.getMessage());
            }
        }

        private void sessions() {
            List<Session> all = store.list();
            if (all.isEmpty()) {
                System.out.println("  还没有存过任何会话");
                return;
            }
            System.out.println("  共 " + all.size() + " 个会话（按修改时间倒序，* 是当前）：");
            for (Session item : all) {
                System.out.println("  " + (item.id().equals(session.id()) ? "*" : " ") + " "
                        + item.id() + "  " + item.history().size() + " 条  "
                        + Session.formatTime(item.updatedAt()));
            }
        }

        private void use(String[] parts) {
            if (parts.length < 2) {
                System.out.println("  用法：/use <会话 id>（用 /sessions 看有哪些）");
                return;
            }
            Session target;
            try {
                target = store.load(parts[1]);
            } catch (RuntimeException e) {
                System.out.println("  切换失败：" + e.getMessage());
                return;
            }
            save();   // 先存当前会话，再切
            ensureSystem(target, skills);
            bind(agent, target);
            session = target;
            System.out.println("  已切换到会话 " + target.id()
                    + "（" + target.history().size() + " 条历史）");
        }

        private void trace(String[] parts) {
            if (parts.length < 2) {
                System.out.println("  用法：/trace on|off（当前 "
                        + (Trace.enabled() ? "on" : "off") + "）");
                return;
            }
            String value = parts[1].toLowerCase(Locale.ROOT);
            if (!"on".equals(value) && !"off".equals(value)) {
                System.out.println("  只认 on / off，收到的是：" + parts[1]);
                return;
            }
            boolean on = "on".equals(value);
            Trace.enable(on);
            System.out.println("  报文观察已" + (on ? "开启（原始 JSON 打到 stderr）" : "关闭"));
        }

        /** /mcp —— 查看 MCP server 与工具状态。 */
        @SuppressWarnings("unchecked")
        private void mcp() {
            System.out.println("  MCP 配置：" + mcp.configPath()
                    + (mcp.configured() ? "" : "（文件不存在）"));
            List<Map<String, Object>> servers =
                    (List<Map<String, Object>>) mcp.status().get("servers");
            if (servers.isEmpty()) {
                System.out.println("  没有配置 MCP server。工作区放一个 mcp.json，在 mcpServers 下加一项即可。");
                return;
            }
            for (Map<String, Object> server : servers) {
                boolean connected = Boolean.TRUE.equals(server.get("connected"));
                System.out.println("  " + (connected ? "●" : "○") + " "
                        + server.get("name") + " [" + server.get("transport") + "]"
                        + (connected
                        ? "  tools=" + ((List<?>) server.get("tools")).size()
                        + " resources=" + server.get("resources")
                        + " prompts=" + server.get("prompts")
                        : "  " + server.get("error")));
                if (connected) {
                    for (Object tool : (List<?>) server.get("tools")) {
                        System.out.println("      - " + tool);
                    }
                }
            }
        }

        /** /context —— 按资产类别拆上下文 token。 */
        private void context() {
            ContextReport report = ContextReport.of(
                    agent.history(),
                    tools.schemas(),
                    skills.promptSection(),
                    agent.lastUsage(),
                    ModelConfig.contextWindow(),
                    ModelConfig.compactThreshold());
            System.out.println(report.render());
        }

        /** /skills —— 查看 L1 清单（不加载正文）。 */
        private void skills() {
            System.out.println("  技能目录：" + (skills.root() == null ? "未配置" : skills.root()));
            if (skills.isEmpty()) {
                System.out.println("  没有加载技能。工作区放一个 skills/<name>/SKILL.md 即可。");
                return;
            }
            System.out.println("  已加载 " + skills.size() + " 个（只显示 L1 元数据，正文由模型按需加载）：");
            for (Skill skill : skills.list()) {
                System.out.println("  - " + skill.name() + "：" + skill.description());
                if (!skill.triggers().isEmpty()) {
                    System.out.println("      触发：" + String.join("、", skill.triggers()));
                }
                int files = skills.files(skill).size();
                if (files > 0) {
                    System.out.println("      附件：" + files + " 个");
                }
            }
        }

        private void help() {
            System.out.println("  命令：");
            System.out.println("    /new            新建会话并切换（当前会话会先保存）");
            System.out.println("    /history        当前会话 id、消息条数、估算 token");
            System.out.println("    /compact        手动压缩一次上下文");
            System.out.println("    /sessions       列出所有会话（id + 条数 + 修改时间）");
            System.out.println("    /use <id>       切换到指定会话");
            System.out.println("    /mode [档位]    查看或切换审批档位");
            System.out.println("    /mcp            查看 MCP server / 工具状态");
            System.out.println("    /skills         查看已加载的技能（L1 清单）");
            System.out.println("    /context        查看上下文 token 拆解");
            System.out.println("    /trace on|off   开关报文观察（原始 JSON 打到 stderr）");
            System.out.println("    /help           显示这份帮助");
            System.out.println("    exit / quit     退出");
        }

        /** /mode —— 查看或切换审批档位。 */
        private void mode(String[] parts) {
            if (parts.length < 2) {
                System.out.println("  当前档位：" + tools.mode().label()
                        + "（" + tools.mode() + "）");
                System.out.println("    confirm  变更前确认 —— 读随便，改文件和跑命令都问你");
                System.out.println("    auto     自主模式   —— 只在写文件时问，读和跑命令放行");
                System.out.println("    full     完全访问   —— 什么都不问（危险）");
                System.out.println("  切换：/mode auto");
                return;
            }
            ApprovalMode target = switch (parts[1].toLowerCase(Locale.ROOT)) {
                case "confirm", "确认" -> ApprovalMode.CONFIRM_CHANGES;
                case "auto", "自主" -> ApprovalMode.AUTO;
                case "full", "完全" -> ApprovalMode.FULL_ACCESS;
                default -> null;
            };
            if (target == null) {
                System.out.println("  不认识的档位：" + parts[1] + "。可选：confirm / auto / full");
                return;
            }
            tools.mode(target);
            System.out.println("  已切到：" + target.label());
            if (target == ApprovalMode.FULL_ACCESS) {
                System.out.println("  ⚠ 完全访问：模型改文件、跑命令都不会再问你");
            }
        }

        /**
         * 把 AgentLoop 的最新历史搬回会话，再落盘。
         * <p>
         * 存不下来只警告不抛出：磁盘满了不该让正在进行的对话中断，
         * 但必须让人看见——不然以为存上了，下次启动才发现白聊。
         */
        private void save() {
            session.history().clear();
            session.history().addAll(agent.history());
            try {
                store.save(session);
            } catch (RuntimeException e) {
                System.out.println();
                System.out.println("  ⚠ 会话保存失败：" + e.getMessage());
            }
        }
    }
}
