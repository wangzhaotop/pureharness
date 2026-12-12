package cn.codez.pureharness.core;

import cn.codez.pureharness.core.skills.Skill;
import cn.codez.pureharness.core.skills.SkillRegistry;
import cn.codez.pureharness.core.tools.TodoTool;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.mcp.McpManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Phase 3/4 后端自检：项目记忆、计划清单、技能热加载、MCP 热加载。
 * <p>
 * 全程离线、不联网、不要 API Key；数据写临时目录，不碰 {@code ~/.pureharness}。
 * <pre>
 * mvn -q test-compile
 * java -cp target/classes:target/test-classes:... cn.codez.pureharness.core.Phase34Check
 * </pre>
 * 覆盖五件事：
 * <ol>
 *   <li>{@link ProjectMemory}：读取 / {@code AGENTS.local.md} 优先级 / 32KB 截断 / 不存在时的空内容</li>
 *   <li>{@link TodoItem} + {@link SessionStore}：清单存盘再读回来</li>
 *   <li>{@link TodoTool}：写清单、改状态、只读、清空</li>
 *   <li>{@link McpManager#reload()}：没有配置文件时不炸，重复 reload 也不炸</li>
 *   <li>{@link SkillRegistry#reload()}：清空重扫，新增 / 删除技能都能反映出来</li>
 * </ol>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
public final class Phase34Check {

    private static int passed;
    private static int failed;

    private Phase34Check() {
    }

    public static void main(String[] args) throws IOException {
        System.out.println("Phase34Check —— 项目记忆 / 计划清单 / 技能热加载 / MCP 热加载");

        Path temp = Files.createTempDirectory("pureharness-phase34-check");
        System.out.println("临时目录：" + temp);

        try {
            projectMemory(temp);
            todoRoundTrip(temp);
            todoTool(temp);
            mcpReload(temp);
            skillReload(temp);
        } finally {
            deleteTree(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ============================================================
    // ① ProjectMemory
    // ============================================================
    private static void projectMemory(Path temp) throws IOException {
        System.out.println();
        System.out.println("① ProjectMemory：读取 / 优先级 / 截断 / 缺失");

        // ---- 两个文件都没有 ----
        Path emptyRoot = Files.createDirectories(temp.resolve("memory-empty"));
        ProjectMemory none = new ProjectMemory(emptyRoot);
        check("没有文件时 exists() 为 false", !none.exists());
        check("没有文件时 content() 是空串", none.content().isEmpty());
        check("没有文件时 updatedAt() 是 0", none.updatedAt() == 0);
        check("没有文件时 path() 指向 AGENTS.md",
                none.path().getFileName().toString().equals(ProjectMemory.SHARED_FILE));
        check("没有文件时 promptSection() 是空串", none.promptSection().isEmpty());

        // ---- 只有 AGENTS.md ----
        Path sharedRoot = Files.createDirectories(temp.resolve("memory-shared"));
        Files.writeString(sharedRoot.resolve("AGENTS.md"), "# 规则\n用 JDK 17 编译。\n");
        ProjectMemory shared = new ProjectMemory(sharedRoot);
        check("只有 AGENTS.md 时 exists() 为 true", shared.exists());
        check("读到 AGENTS.md 内容", shared.content().contains("用 JDK 17 编译"));
        check("path() 指向 AGENTS.md",
                shared.path().getFileName().toString().equals(ProjectMemory.SHARED_FILE));
        check("updatedAt() 有值", shared.updatedAt() > 0);
        check("promptSection 带标题", shared.promptSection().contains("项目规则（来自 AGENTS.md）"));
        check("promptSection 带正文", shared.promptSection().contains("用 JDK 17 编译"));

        // ---- 两个都有：local 优先 ----
        Path bothRoot = Files.createDirectories(temp.resolve("memory-both"));
        Files.writeString(bothRoot.resolve("AGENTS.md"), "SHARED-RULE\n");
        Files.writeString(bothRoot.resolve("AGENTS.local.md"), "LOCAL-RULE\n");
        ProjectMemory both = new ProjectMemory(bothRoot);
        check("两个都有时 exists() 为 true", both.exists());
        check("local 优先：读到 LOCAL-RULE", both.content().contains("LOCAL-RULE"));
        check("local 优先：读不到 SHARED-RULE", !both.content().contains("SHARED-RULE"));
        check("path() 指向 AGENTS.local.md",
                both.path().getFileName().toString().equals(ProjectMemory.LOCAL_FILE));
        check("promptSection 只带 local 内容",
                both.promptSection().contains("LOCAL-RULE")
                        && !both.promptSection().contains("SHARED-RULE"));

        // 删掉 local 之后应回落到 shared——这是"现查"而不是"构造时定死"的证据
        try {
            Files.delete(bothRoot.resolve("AGENTS.local.md"));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        check("删掉 local 后回落到 AGENTS.md", both.content().contains("SHARED-RULE"));
        check("删掉 local 后 path() 变回 AGENTS.md",
                both.path().getFileName().toString().equals(ProjectMemory.SHARED_FILE));

        // ---- 截断 ----
        Path bigRoot = Files.createDirectories(temp.resolve("memory-big"));
        StringBuilder big = new StringBuilder();
        // 48KB，明确超过 32KB 上限；尾部放个标记，验证它被切掉了
        for (int i = 0; i < 3000; i++) {
            big.append("0123456789ABCDEF");   // 48000 字符
        }
        String bigText = big + "TAIL-MARKER";
        Files.writeString(bigRoot.resolve("AGENTS.md"), bigText);
        ProjectMemory capped = new ProjectMemory(bigRoot);
        String content = capped.content();
        System.out.println("   原文件 " + bigText.length() + " 字符，读回 " + content.length() + " 字符");
        check("超长内容被截断", content.length() < bigText.length());
        check("截断后仍超过上限附近（没有砍到零）", content.length() >= ProjectMemory.MAX_CHARS);
        check("截断后带提示尾巴", content.contains("已截断"));
        check("截断后不含尾部标记", !content.contains("TAIL-MARKER"));

        // ---- 空白文件 ----
        Path blankRoot = Files.createDirectories(temp.resolve("memory-blank"));
        Files.writeString(blankRoot.resolve("AGENTS.md"), "   \n\n  \n");
        ProjectMemory blank = new ProjectMemory(blankRoot);
        check("空白文件 exists() 仍为 true", blank.exists());
        check("空白文件 content() 归一化成空串", blank.content().isEmpty());
        check("空白文件 promptSection() 是空串", blank.promptSection().isEmpty());

        // ---- 参数校验 ----
        expectError("null 根目录要报错", () -> new ProjectMemory(null));

        // ---- 编码：中文不该被切坏 ----
        Path cjkRoot = Files.createDirectories(temp.resolve("memory-cjk"));
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < 40000; i++) {
            cjk.append('规');
        }
        Files.writeString(cjkRoot.resolve("AGENTS.md"), cjk.toString(), StandardCharsets.UTF_8);
        String cjkContent = new ProjectMemory(cjkRoot).content();
        check("中文超长文件按字符截断", cjkContent.startsWith("规规规"));
        check("中文截断后没有乱码（U+FFFD）", !cjkContent.contains("\uFFFD"));
    }

    // ============================================================
    // ② TodoItem + SessionStore 往返
    // ============================================================
    private static void todoRoundTrip(Path temp) {
        System.out.println();
        System.out.println("② TodoItem：状态解析 + 存盘往返");

        check("null 状态解析成 pending",
                TodoItem.Status.parse(null) == TodoItem.Status.PENDING);
        check("in_progress 解析正确",
                TodoItem.Status.parse("in_progress") == TodoItem.Status.IN_PROGRESS);
        check("in-progress 也能解析",
                TodoItem.Status.parse("in-progress") == TodoItem.Status.IN_PROGRESS);
        check("大写 DONE 也能解析",
                TodoItem.Status.parse("DONE") == TodoItem.Status.DONE);
        check("中文“进行中”也能解析",
                TodoItem.Status.parse("进行中") == TodoItem.Status.IN_PROGRESS);
        check("乱写降级成 pending",
                TodoItem.Status.parse("something-else") == TodoItem.Status.PENDING);
        check("wireName 是 pending/in_progress/done",
                TodoItem.Status.PENDING.wireName().equals("pending")
                        && TodoItem.Status.IN_PROGRESS.wireName().equals("in_progress")
                        && TodoItem.Status.DONE.wireName().equals("done"));

        TodoItem bare = new TodoItem(null, "  改 A  ", null);
        check("缺 id 时自动补一个", !bare.id().isBlank());
        check("text 被 strip", bare.text().equals("改 A"));
        check("缺状态默认 pending", bare.status() == TodoItem.Status.PENDING);
        check("withStatus 产生新对象", bare.withStatus(TodoItem.Status.DONE) != bare);
        check("withStatus 不破坏原对象", bare.status() == TodoItem.Status.PENDING);
        check("done() 跟着状态走", bare.withStatus(TodoItem.Status.DONE).done());

        // ---- 存盘 / 读回 ----
        Path sessions = temp.resolve("sessions-todos");
        SessionStore store = new SessionStore(sessions);

        Session session = new Session("20200101-000001", 1_577_836_800_000L);
        session.history().add(Message.system("你是编程助手"));
        session.history().add(Message.user("帮我重构"));
        session.setTodos(List.of(
                new TodoItem("1", "读现有实现", TodoItem.Status.DONE),
                new TodoItem("2", "抽接口", TodoItem.Status.IN_PROGRESS),
                new TodoItem("3", "跑测试", TodoItem.Status.PENDING)));
        store.save(session);

        Session loaded = store.load(session.id());
        System.out.println("   读回清单：" + loaded.todos().size() + " 条");
        check("清单条数一致", loaded.todos().size() == 3);
        check("第一条 id 一致", "1".equals(loaded.todos().get(0).id()));
        check("第一条正文一致", "读现有实现".equals(loaded.todos().get(0).text()));
        check("第一条状态是 done",
                loaded.todos().get(0).status() == TodoItem.Status.DONE);
        check("第二条状态是 in_progress",
                loaded.todos().get(1).status() == TodoItem.Status.IN_PROGRESS);
        check("第三条状态是 pending",
                loaded.todos().get(2).status() == TodoItem.Status.PENDING);

        String raw = readString(sessions.resolve(session.id() + ".json"));
        check("落盘里有 todos 字段", raw.contains("\"todos\""));
        check("落盘里状态是 in_progress 字面量", raw.contains("\"in_progress\""));

        // ---- 没有清单的会话不写字段 ----
        Session plain = new Session("20200101-000002", 1_577_836_800_000L);
        plain.history().add(Message.user("随便聊聊"));
        store.save(plain);
        String plainRaw = readString(sessions.resolve(plain.id() + ".json"));
        check("空清单不落盘", !plainRaw.contains("\"todos\""));
        check("空清单读回来是空表", store.load(plain.id()).todos().isEmpty());

        // ---- 老文件：没有 todos 字段 ----
        Path legacyRoot = temp.resolve("sessions-legacy");
        createDirs(legacyRoot);
        writeString(legacyRoot.resolve("20190101-000000.json"), """
                {
                  "id": "20190101-000000",
                  "createdAt": 1546300800000,
                  "messages": [{"role": "user", "content": "老会话"}]
                }
                """);
        Session legacy = new SessionStore(legacyRoot).load("20190101-000000");
        check("老文件读得开", legacy != null && legacy.history().size() == 1);
        check("老文件默认空清单", legacy.todos().isEmpty());

        // ---- 坏清单：逐条跳过，好的一条留下 ----
        Path brokenRoot = temp.resolve("sessions-broken-todos");
        createDirs(brokenRoot);
        writeString(brokenRoot.resolve("20200101-000003.json"), """
                {
                  "id": "20200101-000003",
                  "createdAt": 1577836800000,
                  "messages": [],
                  "todos": [
                    {"id": "1", "text": "好的一条", "status": "done"},
                    {"id": "2"},
                    "字符串也能读",
                    null,
                    123
                  ]
                }
                """);
        Session broken = new SessionStore(brokenRoot).load("20200101-000003");
        check("坏清单不影响会话打开", broken != null);
        check("没有正文的条目被跳过", broken.todos().size() == 2);
        check("好的一条还在", "好的一条".equals(broken.todos().get(0).text()));
        check("纯字符串条目也能读", "字符串也能读".equals(broken.todos().get(1).text()));
        check("纯字符串条目自动补 id", !broken.todos().get(1).id().isBlank());

        // ---- setTodos 是活引用，不换对象 ----
        List<TodoItem> reference = session.todos();
        session.setTodos(List.of(new TodoItem("9", "新的一条")));
        check("setTodos 复用同一个 list 对象", reference == session.todos());
        check("setTodos 换掉了内容", session.todos().size() == 1
                && "新的一条".equals(session.todos().get(0).text()));
        session.setTodos(null);
        check("setTodos(null) 清空", session.todos().isEmpty());
    }

    // ============================================================
    // ③ TodoTool
    // ============================================================
    private static void todoTool(Path temp) {
        System.out.println();
        System.out.println("③ TodoTool：写清单 / 改状态 / 只读 / 清空");

        Session session = new Session("20200101-000010", 1_577_836_800_000L);
        TodoTool tool = new TodoTool(session);

        check("工具名是 todo", "todo".equals(tool.name()));
        check("描述里提到 items", tool.description().contains("items"));
        check("默认风险是 LOW", tool.risk(Map.of()) == Risk.LOW);
        check("参数 schema 有 items", tool.parameters()
                .toString().contains("items"));

        // ---- 只读：一开始没有计划 ----
        String empty = tool.execute(Map.of());
        check("没有计划时只读给出提示", empty.contains("当前没有计划"));
        check("只读不创建条目", session.todos().isEmpty());

        // ---- 写入 ----
        String written = tool.execute(Map.of("items", List.of(
                Map.of("id", "1", "text", "读代码", "status", "done"),
                Map.of("id", "2", "text", "改代码", "status", "in_progress"),
                Map.of("id", "3", "text", "跑测试", "status", "pending"))));
        System.out.println(indent(written));
        check("写入后清单三条", session.todos().size() == 3);
        check("返回值含清单标题", written.contains("计划清单"));
        check("返回值标出已完成", written.contains("[x]"));
        check("返回值标出进行中", written.contains("[~]"));
        check("返回值标出待办", written.contains("[ ]"));
        check("返回值含进度", written.contains("1/3"));
        check("返回值提示还剩几条", written.contains("还剩 2 条"));
        check("状态被正确解析",
                session.todos().get(1).status() == TodoItem.Status.IN_PROGRESS);

        // ---- 只读：现在读得到 ----
        String readBack = tool.execute(Map.of());
        check("只读返回当前清单", readBack.contains("改代码"));
        check("只读也带进度", readBack.contains("1/3"));
        check("只读不改清单", session.todos().size() == 3);

        // ---- 整体替换（不是增量） ----
        String replaced = tool.execute(Map.of("items", List.of(
                Map.of("id", "1", "text", "只剩一条", "status", "pending"))));
        check("整份替换后只有一条", session.todos().size() == 1);
        check("替换后是新的那条", replaced.contains("只剩一条"));
        check("替换后旧条目消失", !replaced.contains("跑测试"));

        // ---- 全部完成 ----
        tool.execute(Map.of("items", List.of(
                Map.of("id", "1", "text", "A", "status", "done"),
                Map.of("id", "2", "text", "B", "status", "done"))));
        String allDone = tool.execute(Map.of());
        check("全部完成时进度是 2/2", allDone.contains("2/2"));
        check("全部完成时提示全部完成", allDone.contains("全部完成"));

        // ---- 缺 id / 字符串条目 ----
        tool.execute(Map.of("items", List.of(
                Map.of("text", "没写 id"),
                "纯字符串条目")));
        check("缺 id 自动补", session.todos().size() == 2
                && !session.todos().get(0).id().isBlank());
        check("字符串条目也能写入", "纯字符串条目".equals(session.todos().get(1).text()));
        check("缺状态默认 pending",
                session.todos().get(0).status() == TodoItem.Status.PENDING);

        // ---- 空数组 = 清空 ----
        String cleared = tool.execute(Map.of("items", List.of()));
        check("空数组清空清单", session.todos().isEmpty());
        check("清空有明确回执", cleared.contains("已清空"));

        // ---- 单个对象也接受 ----
        tool.execute(Map.of("items", Map.of("id", "1", "text", "单条对象")));
        check("单个对象也能写入", session.todos().size() == 1
                && "单条对象".equals(session.todos().get(0).text()));

        // ---- 超长正文被截断 ----
        tool.execute(Map.of("items", List.of(
                Map.of("id", "1", "text", "长".repeat(500)))));
        check("超长正文被截断", session.todos().get(0).text().length() <= 201);

        // ---- 参数校验 ----
        expectError("session 为 null 要报错", () -> new TodoTool(null));

        // ---- 工具能注册进 ToolRegistry 并被调用 ----
        Session registrySession = new Session("20200101-000011", 1_577_836_800_000L);
        ToolRegistry registry = new ToolRegistry().register(new TodoTool(registrySession));
        check("注册表里有 todo", registry.get("todo") != null);
        check("注册表 schema 里也有 todo",
                registry.schemas().stream().anyMatch(entry ->
                        entry.toString().contains("name=todo")));
        String viaRegistry = registry.execute("todo",
                "{\"items\":[{\"id\":\"1\",\"text\":\"走注册表\",\"status\":\"pending\"}]}");
        check("走注册表调用能写清单", registrySession.todos().size() == 1);
        check("走注册表调用有回执", viaRegistry.contains("走注册表"));
    }

    // ============================================================
    // ④ McpManager.reload
    // ============================================================
    private static void mcpReload(Path temp) throws IOException {
        System.out.println();
        System.out.println("④ McpManager.reload：没有配置也不能炸");

        // ---- 没有配置文件 ----
        Path missing = temp.resolve("no-such-mcp.json");
        McpManager manager = McpManager.load(missing);
        try {
            check("没有配置时 configured() 为 false", !manager.configured());
            check("没有配置时 server 列表为空", servers(manager.status()).isEmpty());
            manager.reload();
            check("没有配置时 reload 不抛异常", true);
            check("reload 后仍然没配置", !manager.configured());
            check("reload 后 server 列表仍为空", servers(manager.status()).isEmpty());
            // 连续 reload 两次：状态清理要幂等
            manager.reload();
            manager.reload();
            check("连续 reload 也不炸", servers(manager.status()).isEmpty());
        } finally {
            manager.close();
        }

        // ---- 坏 server：reload 之后还是"连不上"，而不是抛异常 ----
        Path config = temp.resolve("mcp-bad.json");
        Files.writeString(config, """
                {"mcpServers":{"bad":{"command":"definitely-not-a-real-command-phase34"}}}
                """);
        McpManager broken = McpManager.load(config);
        try {
            check("坏配置也能读出来", broken.configured());
            check("坏 server 有一条记录", servers(broken.status()).size() == 1);
            broken.reload();
            check("坏 server 上 reload 不抛异常", true);
            List<Map<String, Object>> after = servers(broken.status());
            check("reload 后仍然只有一条记录（没有叠加）", after.size() == 1);
            check("reload 后仍然是未连接", !Boolean.TRUE.equals(after.get(0).get("connected")));
            check("reload 后仍然有错误信息",
                    !String.valueOf(after.get(0).get("error")).isBlank());
        } finally {
            broken.close();
        }

        // ---- reload 会重新读盘：改完配置能生效 ----
        Path config2 = temp.resolve("mcp-swap.json");
        Files.writeString(config2, """
                {"mcpServers":{"first":{"command":"definitely-not-a-real-command-a"}}}
                """);
        McpManager swapping = McpManager.load(config2);
        try {
            check("初始读到一个 server", servers(swapping.status()).size() == 1);
            check("初始 server 叫 first",
                    "first".equals(servers(swapping.status()).get(0).get("name")));
            Files.writeString(config2, """
                    {"mcpServers":{
                      "second":{"command":"definitely-not-a-real-command-b"},
                      "third":{"command":"definitely-not-a-real-command-c"}}}
                    """);
            swapping.reload();
            List<Map<String, Object>> afterSwap = servers(swapping.status());
            check("reload 后读到了新配置（两个）", afterSwap.size() == 2);
            check("旧 server 被清掉了", afterSwap.stream()
                    .noneMatch(item -> "first".equals(item.get("name"))));
            check("新 server 都在", afterSwap.stream()
                    .anyMatch(item -> "second".equals(item.get("name")))
                    && afterSwap.stream()
                    .anyMatch(item -> "third".equals(item.get("name"))));

            // 配置被删掉：reload 后应该变成"没有配置"
            Files.delete(config2);
            swapping.reload();
            check("配置文件被删后 reload 归零", !swapping.configured());
            check("配置文件被删后 server 列表为空", servers(swapping.status()).isEmpty());
        } finally {
            swapping.close();
        }

        // ---- attach 的注册表：reload 后旧 MCP 工具要被摘掉 ----
        Path config3 = temp.resolve("mcp-attach.json");
        Files.writeString(config3, """
                {"mcpServers":{"bad":{"command":"definitely-not-a-real-command-d"}}}
                """);
        McpManager attachManager = McpManager.load(config3);
        try {
            ToolRegistry registry = new ToolRegistry().register(new cn.codez.pureharness.core.tools.GetTimeTool());
            attachManager.attach(registry);
            check("attach 之后本地工具还在", registry.get("get_time") != null);
            attachManager.reload();
            check("reload 之后本地工具没被误删", registry.get("get_time") != null);
            check("reload 之后 MCP 工具数为 0（坏 server 没工具）",
                    attachManager.toolNames().isEmpty());
        } finally {
            attachManager.close();
        }
    }

    // ============================================================
    // ⑤ SkillRegistry.reload
    // ============================================================
    private static void skillReload(Path temp) throws IOException {
        System.out.println();
        System.out.println("⑤ SkillRegistry.reload：清空重扫");

        Path skillsDir = Files.createDirectories(temp.resolve("skills"));
        writeSkill(skillsDir, "alpha", "第一个技能。", "alpha-body");
        writeSkill(skillsDir, "beta", "第二个技能。", "beta-body");

        SkillRegistry registry = SkillRegistry.load(skillsDir);
        check("初始加载两个技能", registry.size() == 2);
        check("all() 也是两个", registry.all().size() == 2);
        check("all() 返回不可变列表", isImmutable(registry.all()));
        check("manifest 含两个技能",
                registry.manifest().contains("alpha") && registry.manifest().contains("beta"));

        // ---- 新增技能后 reload ----
        writeSkill(skillsDir, "gamma", "第三个技能。", "gamma-body");
        check("reload 之前看不到新技能", registry.size() == 2);
        registry.reload();
        check("reload 之后看到新技能", registry.size() == 3);
        check("reload 之后 manifest 也更新", registry.manifest().contains("gamma"));
        check("reload 之后三个加载工具都还在", registry.tools().size() == 3);
        Skill gamma = registry.all().stream()
                .filter(skill -> "gamma".equals(skill.name()))
                .findFirst().orElse(null);
        check("新技能能被 require 拿到", gamma != null
                && registry.require("gamma").name().equals("gamma"));
        check("新技能的正文没进 L1", !registry.manifest().contains("gamma-body"));

        // ---- 删掉技能后 reload：必须真的消失 ----
        Files.delete(skillsDir.resolve("alpha").resolve("SKILL.md"));
        Files.delete(skillsDir.resolve("alpha"));
        registry.reload();
        check("reload 之后被删的技能消失", registry.size() == 2);
        check("reload 之后 manifest 里没有 alpha", !registry.manifest().contains("alpha"));
        expectError("require 被删的技能要报错", () -> registry.require("alpha"));

        // ---- 目录整个删掉：reload 后归零，不抛异常 ----
        deleteTree(skillsDir);
        registry.reload();
        check("目录被删后 reload 归零", registry.isEmpty());
        check("目录被删后 manifest 是空串", registry.manifest().isEmpty());
        check("目录被删后 promptSection 是空串", registry.promptSection().isEmpty());

        // ---- 目录恢复：reload 能重新扫出来 ----
        createDirs(skillsDir);
        writeSkill(skillsDir, "delta", "第四个技能。", "delta-body");
        registry.reload();
        check("目录恢复后能重新扫出来", registry.size() == 1);
        check("重新扫出来的是 delta", "delta".equals(registry.all().get(0).name()));

        // ---- 重复 reload 幂等 ----
        registry.reload();
        registry.reload();
        check("重复 reload 不重复添加", registry.size() == 1);

        // ---- 扁平 .md 形态也照旧支持 ----
        writeString(skillsDir.resolve("flat.md"), """
                ---
                name: flat
                description: 扁平技能。
                ---
                flat-body
                """);
        registry.reload();
        check("扁平 .md 也能扫出来", registry.size() == 2);
        check("扁平技能名对得上", registry.all().stream()
                .anyMatch(skill -> "flat".equals(skill.name())));

        // ---- reload 后旧的 Skill 对象仍然可用（不是原地改） ----
        List<Skill> before = registry.all();
        registry.reload();
        List<Skill> after = registry.all();
        check("reload 后拿到的是新的快照", before != after);
        check("reload 后快照内容一致", before.size() == after.size());
    }

    // ============================================================
    // 工具方法
    // ============================================================

    private static void writeSkill(Path skillsDir, String name, String description, String body)
            throws IOException {
        Path dir = Files.createDirectories(skillsDir.resolve(name));
        Files.writeString(dir.resolve("SKILL.md"), """
                ---
                name: %s
                description: %s
                triggers: %s
                ---
                # %s

                %s
                """.formatted(name, description, name, name, body));
    }

    private static boolean isImmutable(List<?> list) {
        try {
            @SuppressWarnings("unchecked")
            List<Object> mutable = (List<Object>) list;
            mutable.add("should-fail");
            return false;
        } catch (UnsupportedOperationException e) {
            return true;
        } catch (ClassCastException e) {
            return true;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> servers(Map<String, Object> status) {
        Object raw = status.get("servers");
        return raw instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    private static String indent(String text) {
        if (text == null) {
            return "";
        }
        return text.lines().map(line -> "   " + line)
                .reduce("", (a, b) -> a + b + "\n").stripTrailing();
    }

    private static String readString(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void writeString(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void createDirs(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void expectError(String label, Runnable action) {
        try {
            action.run();
            check(label, false);
        } catch (RuntimeException e) {
            System.out.println("   " + e.getMessage());
            check(label, true);
        }
    }

    private static void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录删不掉不影响验收结论，系统会自己回收
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    private static void check(String label, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  ✓ " + label);
        } else {
            failed++;
            System.out.println("  ✗ " + label);
        }
    }
}
