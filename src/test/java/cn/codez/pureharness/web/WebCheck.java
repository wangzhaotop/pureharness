package cn.codez.pureharness.web;

import cn.codez.pureharness.core.ProjectStore;
import cn.codez.pureharness.core.Session;
import cn.codez.pureharness.core.SessionStore;
import cn.codez.pureharness.core.TodoItem;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.llm.MockChatModel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Web 适配层自检：不联网、不用真模型，验证 HTTP、SSE 和审批回传。
 *
 * <pre>
 * mvn -q test-compile
 * java -cp ... cn.codez.pureharness.web.WebCheck
 * </pre>
 */
public final class WebCheck {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static int passed;
    private static int failed;

    private WebCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pureharness-web-check");
        MockChatModel model = new MockChatModel("mock-web")
                .thenToolCall("call_time", "get_time", "{}")
                .thenReply("时间已经查到了。")
                .thenToolCall("call_write", "fs_write", "{\"path\":\"web-check.txt\",\"content\":\"hello web\\n\"}")
                .thenReply("文件已经写好了。");

        // projects.json 和全局技能目录都写进临时目录：验收不该碰用户真实的 ~/.pureharness
        Path globalRoot = Files.createDirectories(temp.resolve("global"));
        WebServer server = new WebServer(0, model, new SessionStore(temp.resolve("sessions")),
                new Workspace(temp), new ProjectStore(temp.resolve("projects.json")), globalRoot);
        server.start();
        try {
            testConfig(server);
            testMcpStatus(server);
            testCreateAndStream(server);
            testApproval(server, temp);
            testSessionManagement(server);
            testProjects(server, temp);
            testSkillsPanel(server, temp);
            testGlobalSkillsShared(server, temp, globalRoot);
            testMemoryPanel(server, temp);
            testMcpReload(server);
            testTodosAndUsage(server, temp, model);
            testWorkspaceTree(server, temp);
        } finally {
            server.stop();
            deleteRecursively(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testConfig(WebServer server) throws Exception {
        System.out.println("① 配置和静态页面");
        HttpResponse<String> config = get(server, "/api/config");
        check(config.statusCode() == 200, "GET /api/config 返回 200");
        check(config.body().contains("\"model\":\"mock-web\""), "配置返回模型名");
        HttpResponse<String> index = get(server, "/");
        check(index.statusCode() == 200 && index.body().contains("id=\"root\""), "GET / 返回前端入口");
    }

    private static void testMcpStatus(WebServer server) throws Exception {
        System.out.println("② MCP 状态接口");
        HttpResponse<String> response = get(server, "/api/mcp");
        check(response.statusCode() == 200, "GET /api/mcp 返回 200");
        JsonNode node = json(response);
        check(node.path("servers").isArray(), "返回 servers 数组");
        check(!node.path("configured").asBoolean(), "临时工作区没有 mcp.json");
    }

    private static void testCreateAndStream(WebServer server) throws Exception {
        System.out.println("③ 创建会话 + SSE 流式事件");
        JsonNode session = json(post(server, "/api/sessions", "{}"));
        String sessionId = session.path("id").asText();
        check(!sessionId.isBlank(), "POST /api/sessions 返回 id");
        check(session.path("messageCount").asInt() == 0, "新会话不把 system 计为消息");

        String body = postSse(server, "/api/sessions/" + sessionId + "/messages", "{\"content\":\"现在几点了？\"}");
        check(body.contains("event: run.start"), "SSE 有 run.start");
        check(body.contains("event: round.start"), "SSE 有 round.start");
        check(body.contains("event: tool.call"), "SSE 有 tool.call");
        check(body.contains("event: tool.result"), "SSE 有 tool.result");
        check(body.contains("event: message.delta"), "SSE 有 message.delta");
        check(body.contains("event: run.end"), "SSE 有 run.end");

        HttpResponse<String> context = get(server, "/api/sessions/" + sessionId + "/context");
        check(context.statusCode() == 200, "GET /api/sessions/{id}/context 返回 200");
        JsonNode report = json(context);
        check(report.path("usedTokens").asLong() > 0, "上下文拆解有 usedTokens");
        check(report.path("parts").size() >= 5, "上下文拆解有五类资产");
        check(report.path("windowTokens").asInt() > 0, "上下文拆解有窗口容量");
    }

    private static void testApproval(WebServer server, Path workspace) throws Exception {
        System.out.println("④ 审批闸门回传");
        JsonNode session = json(post(server, "/api/sessions", "{}"));
        String sessionId = session.path("id").asText();

        HttpResponse<java.io.InputStream> response = send(
                postRequest(server, "/api/sessions/" + sessionId + "/messages", "{\"content\":\"写一个文件\"}")
        );
        BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        String event = "";
        String approvalId = null;
        String runId = null;
        StringBuilder transcript = new StringBuilder();
        while (true) {
            String line = reader.readLine();
            if (line == null) break;
            transcript.append(line).append('\n');
            if (line.startsWith("event:")) {
                event = line.substring(6).trim();
            } else if (line.startsWith("data:") && "approval.request".equals(event)) {
                JsonNode data = MAPPER.readTree(line.substring(5).trim());
                approvalId = data.path("approvalId").asText();
                runId = data.path("runId").asText();
                break;
            }
        }
        check(approvalId != null && !approvalId.isBlank(), "收到 approval.request");
        check(runId != null && !runId.isBlank(), "approval.request 带 runId");

        if (approvalId != null && runId != null) {
            HttpResponse<String> decision = post(server,
                    "/api/runs/" + runId + "/approvals/" + approvalId,
                    "{\"decision\":\"allow\"}");
            check(decision.statusCode() == 200, "POST 审批决定返回 200");
            String rest = reader.lines().reduce("", (a, b) -> a + b + "\n");
            transcript.append(rest);
            check(transcript.toString().contains("event: run.end"), "批准后 run 正常结束");
        }
        check(Files.exists(workspace.resolve("web-check.txt")), "批准后文件确实写入");
    }

    private static void testSessionManagement(WebServer server) throws Exception {
        System.out.println("⑤ 会话管理：rename / pin / export");
        JsonNode session = json(post(server, "/api/sessions", "{}"));
        String sessionId = session.path("id").asText();
        check(!sessionId.isBlank(), "创建会话用于会话管理检查");

        // 先跑一轮，让 history 里有 user / 助手 / 工具调用，导出才有多样内容可查
        String body = postSse(server, "/api/sessions/" + sessionId + "/messages", "{\"content\":\"现在几点了？\"}");
        check(body.contains("event: run.end"), "会话跑完一轮，便于导出检查");

        // ---- rename ----
        JsonNode rename = json(post(server, "/api/sessions/" + sessionId + "/rename", "{\"title\":\"我的标题\"}"));
        check(rename.path("ok").asBoolean(), "rename 返回 ok=true");
        check(sessionId.equals(rename.path("id").asText()), "rename 返回 id");
        check("我的标题".equals(rename.path("title").asText()), "rename 返回新标题");

        JsonNode detail = json(get(server, "/api/sessions/" + sessionId));
        check("我的标题".equals(detail.path("title").asText()), "详情里 title 用上了新标题");
        check(!detail.path("pinned").asBoolean(), "默认未置顶");

        HttpResponse<String> emptyRename = post(server, "/api/sessions/" + sessionId + "/rename", "{\"title\":\"   \"}");
        check(emptyRename.statusCode() == 400, "空标题 rename 返回 400");

        // ---- pin ----
        JsonNode pinOn = json(post(server, "/api/sessions/" + sessionId + "/pin", "{\"pinned\":true}"));
        check(pinOn.path("ok").asBoolean(), "pin 返回 ok=true");
        check(pinOn.path("pinned").asBoolean(), "pin 返回 pinned=true");
        JsonNode afterPin = json(get(server, "/api/sessions/" + sessionId));
        check(afterPin.path("pinned").asBoolean(), "详情里 pinned=true");

        JsonNode list = json(get(server, "/api/sessions"));
        check(list.isArray() && list.size() > 0, "会话列表非空");
        check(sessionId.equals(list.get(0).path("id").asText()), "置顶会话排在列表最前");

        JsonNode pinOff = json(post(server, "/api/sessions/" + sessionId + "/pin", "{\"pinned\":false}"));
        check(!pinOff.path("pinned").asBoolean(), "pin 返回 pinned=false");

        // ---- export markdown ----
        HttpResponse<String> md = get(server, "/api/sessions/" + sessionId + "/export?format=markdown");
        check(md.statusCode() == 200, "export markdown 返回 200");
        check(md.headers().firstValue("Content-Type").orElse("").startsWith("text/markdown"),
                "Content-Type 是 text/markdown");
        String disposition = md.headers().firstValue("Content-Disposition").orElse("");
        check(disposition.contains("attachment") && disposition.contains(sessionId + ".md"),
                "Content-Disposition 带 attachment 和 <id>.md");
        String markdown = md.body();
        check(markdown.contains("我的标题"), "markdown 含标题");
        check(markdown.contains("现在几点了？"), "markdown 含用户消息");
        check(markdown.contains("工具调用"), "markdown 含工具调用");
        check(markdown.contains("get_time"), "markdown 含工具名");
        check(markdown.contains("工具结果"), "markdown 含工具结果摘要");
        check(markdown.contains("创建时间"), "markdown 含创建时间");

        // 默认（不传 format）也应是 markdown
        HttpResponse<String> mdDefault = get(server, "/api/sessions/" + sessionId + "/export");
        check(mdDefault.headers().firstValue("Content-Type").orElse("").startsWith("text/markdown"),
                "默认导出格式是 markdown");

        // ---- export json ----
        HttpResponse<String> jsonExport = get(server, "/api/sessions/" + sessionId + "/export?format=json");
        check(jsonExport.statusCode() == 200, "export json 返回 200");
        check(jsonExport.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
                "json 导出 Content-Type 是 application/json");
        JsonNode exported = MAPPER.readTree(jsonExport.body());
        check(sessionId.equals(exported.path("id").asText()), "json 导出含会话 id");
        check(exported.path("messages").isArray() && exported.path("messages").size() > 0,
                "json 导出含消息数组");
    }

    /**
     * 项目隔离：列表、新建、切换，以及"切项目 = 换一套会话"。
     * <p>
     * 这一节是 Phase 2 的核心验收——两个项目共用同一个 {@code sessions/} 目录，
     * 但各自的会话绝不能串到对方的列表里。
     */
    private static void testProjects(WebServer server, Path temp) throws Exception {
        System.out.println("⑥ 项目：列表 / 新建 / 切换 / 会话隔离");

        String defaultRoot = temp.toAbsolutePath().normalize().toString();

        // ---- 首次启动自动注册的默认项目 ----
        JsonNode initial = json(get(server, "/api/projects"));
        check(initial.path("projects").isArray(), "GET /api/projects 返回 projects 数组");
        check("default".equals(initial.path("activeProjectId").asText()),
                "activeProjectId 是 default");
        check(initial.path("projects").size() == 1, "默认只有一个项目");

        JsonNode defaultProject = initial.path("projects").get(0);
        check("default".equals(defaultProject.path("id").asText()), "默认项目 id 是 default");
        check(temp.getFileName().toString().equals(defaultProject.path("name").asText()),
                "默认项目名取启动目录末级名");
        check(defaultRoot.equals(defaultProject.path("rootPath").asText()),
                "默认项目根目录是启动目录");
        check(defaultProject.path("createdAt").asLong() > 0, "默认项目有 createdAt");
        check(defaultProject.path("lastOpenedAt").asLong() > 0, "默认项目有 lastOpenedAt");

        // ---- /api/config 带上项目信息 ----
        JsonNode config = json(get(server, "/api/config"));
        check("default".equals(config.path("projectId").asText()), "config 带 projectId");
        check(temp.getFileName().toString().equals(config.path("projectName").asText()),
                "config 带 projectName");
        check(defaultRoot.equals(config.path("projectRoot").asText()), "config 带 projectRoot");
        check(defaultRoot.equals(config.path("workspace").asText()),
                "config 的 workspace 等于项目根目录");

        int defaultSessionCount = json(get(server, "/api/sessions")).size();
        check(defaultSessionCount > 0, "默认项目里已经有前面建的会话");

        // ---- 新建项目：服务端建目录 + 自动成为 active ----
        Path projectBRoot = temp.resolve("project-b");
        check(!Files.exists(projectBRoot), "新建前目录不存在");
        HttpResponse<String> createdResponse = post(server, "/api/projects",
                "{\"name\":\"项目B\",\"rootPath\":\"" + jsonEscape(projectBRoot) + "\"}");
        check(createdResponse.statusCode() == 200, "POST /api/projects 返回 200");
        JsonNode afterCreate = json(createdResponse);
        check(afterCreate.path("projects").size() == 2, "创建后列表有两个项目");
        check(Files.isDirectory(projectBRoot), "服务端把项目目录建出来了");
        String projectBId = afterCreate.path("activeProjectId").asText();
        check(projectBId.startsWith("p_"), "新项目自动成为 active");
        check(hasProject(afterCreate.path("projects"), projectBId), "新项目也在列表里");

        // ---- 切项目后 config 跟着变 ----
        JsonNode configB = json(get(server, "/api/config"));
        check(projectBId.equals(configB.path("projectId").asText()),
                "config 的 projectId 跟着切");
        check("项目B".equals(configB.path("projectName").asText()),
                "config 的 projectName 是新项目");
        check(projectBRoot.toAbsolutePath().normalize().toString()
                        .equals(configB.path("projectRoot").asText()),
                "config 的 projectRoot 指向新目录");
        check(projectBRoot.toAbsolutePath().normalize().toString()
                        .equals(configB.path("workspace").asText()),
                "config 的 workspace 也换成新项目");

        // ---- 会话隔离：新项目里看不到默认项目的会话 ----
        JsonNode sessionsB = json(get(server, "/api/sessions"));
        check(sessionsB.size() == 0, "新项目里没有会话（默认项目的会话没串过来）");

        JsonNode sessionB = json(post(server, "/api/sessions", "{}"));
        String sessionBId = sessionB.path("id").asText();
        check(!sessionBId.isBlank(), "新项目里能建会话");

        JsonNode listB = json(get(server, "/api/sessions"));
        check(listB.size() == 1, "新项目里只看到自己那一个会话");
        check(sessionBId.equals(listB.get(0).path("id").asText()), "列表里就是刚建的会话");

        // ---- /api/mcp 用的是当前项目的 mcp.json ----
        JsonNode mcpB = json(get(server, "/api/mcp"));
        check(!mcpB.path("configured").asBoolean(), "新项目没有 mcp.json");
        check(mcpB.path("configPath").asText()
                        .startsWith(projectBRoot.toAbsolutePath().normalize().toString()),
                "mcp 配置路径指向新项目根");

        // ---- 切回默认项目：会话列表回到原来那套 ----
        HttpResponse<String> openedResponse = post(server, "/api/projects/default/open", "");
        check(openedResponse.statusCode() == 200, "POST /api/projects/{id}/open 返回 200");
        JsonNode openedConfig = json(openedResponse);
        check("default".equals(openedConfig.path("projectId").asText()),
                "open 返回的 config 是切回后的项目");

        JsonNode sessionsBack = json(get(server, "/api/sessions"));
        check(sessionsBack.size() == defaultSessionCount, "切回默认项目，会话数恢复");
        check(!hasSession(sessionsBack, sessionBId), "新项目的会话没有混进来");

        JsonNode projectsAfter = json(get(server, "/api/projects"));
        check("default".equals(projectsAfter.path("activeProjectId").asText()),
                "切回后 activeProjectId 是 default");
        check(projectsAfter.path("projects").size() == 2, "两个项目都还在");

        // ---- 再切到项目 B：它自己的会话还在 ----
        JsonNode reopened = json(post(server, "/api/projects/" + projectBId + "/open", ""));
        check(projectBId.equals(reopened.path("projectId").asText()), "切到项目 B 成功");
        JsonNode listBAgain = json(get(server, "/api/sessions"));
        check(listBAgain.size() == 1, "项目 B 的会话还在");
        check(sessionBId.equals(listBAgain.get(0).path("id").asText()), "还是同一个会话");

        // ---- 参数校验 ----
        check(post(server, "/api/projects",
                        "{\"name\":\"   \",\"rootPath\":\"/tmp/x\"}").statusCode() == 400,
                "空名字新建返回 400");
        check(post(server, "/api/projects",
                        "{\"name\":\"没路径\"}").statusCode() == 400,
                "缺 rootPath 返回 400");
        check(post(server, "/api/projects/p_does_not_exist/open", "").statusCode() == 404,
                "open 不存在的项目返回 404");

        // 收尾：切回默认项目，别影响其它检查
        post(server, "/api/projects/default/open", "");
        check("default".equals(json(get(server, "/api/projects")).path("activeProjectId").asText()),
                "收尾切回 default");
    }

    /**
     * 技能面板与热加载：{@code GET /api/skills} / {@code POST /api/skills/reload}。
     * <p>
     * 关键是"热"：往 {@code skills/} 里扔一个新技能，不重启进程就该在清单里看到。
     */
    private static void testSkillsPanel(WebServer server, Path temp) throws Exception {
        System.out.println("⑦ 技能面板：清单 / 热加载");

        // 前面 testProjects 收尾时切回了 default，这里用的是默认项目的 skills/
        JsonNode initial = json(get(server, "/api/skills"));
        check(initial.path("projectId").asText().equals("default"),
                "GET /api/skills 带 projectId");
        check(initial.path("rootPath").asText().contains("skills"),
                "GET /api/skills 带 rootPath");
        check(initial.path("skills").isArray(), "GET /api/skills 返回 skills 数组");
        int before = initial.path("skills").size();

        // 临时目录里没有 skills/，所以应该是空的
        check(before == 0, "没有 skills/ 时清单为空");

        // ---- 造两个技能，reload 之后要能看到 ----
        Path skillsDir = temp.resolve("skills");
        Files.createDirectories(skillsDir.resolve("web-review"));
        Files.writeString(skillsDir.resolve("web-review").resolve("SKILL.md"), """
                ---
                name: web-review
                description: 审查 Web 改动。
                triggers: review, 评审
                ---
                BODY-SHOULD-NOT-APPEAR
                """);
        Files.writeString(skillsDir.resolve("web-report.md"), """
                ---
                name: web-report
                description: 生成周报。
                triggers:
                  - 周报
                ---
                REPORT-BODY
                """);

        // reload 之前还是旧的
        check(json(get(server, "/api/skills")).path("skills").size() == 0,
                "reload 之前看不到新技能");

        JsonNode reloaded = json(post(server, "/api/skills/reload", "{}"));
        check(reloaded.path("reloaded").asBoolean(), "POST /api/skills/reload 返回 reloaded=true");
        check(reloaded.path("skills").size() == 2, "reload 之后有两个技能");
        check(reloaded.path("evictedRuntimes").isNumber(), "reload 返回 evictedRuntimes");
        check(reloaded.path("projectId").asText().equals("default"), "reload 也带 projectId");

        // 字段齐全，且不含正文
        JsonNode review = findBy(reloaded.path("skills"), "name", "web-review");
        check(review != null, "清单里有 web-review");
        check(review != null && review.path("description").asText().contains("审查 Web"),
                "技能带 description");
        check(review != null && review.path("triggers").isArray()
                && review.path("triggers").size() == 2, "技能带 triggers 数组");
        check(review != null && review.path("triggers").get(1).asText().equals("评审"),
                "triggers 内容对得上");
        check(!reloaded.toString().contains("BODY-SHOULD-NOT-APPEAR"),
                "清单里不含技能正文（渐进式披露）");
        check(!reloaded.toString().contains("REPORT-BODY"), "扁平技能正文也不下发");

        // 再 GET 一次：状态是持久的，不是 reload 的返回值特产
        JsonNode after = json(get(server, "/api/skills"));
        check(after.path("skills").size() == 2, "reload 之后 GET 也能看到两个技能");
        check(findBy(after.path("skills"), "name", "web-report") != null,
                "扁平 .md 技能也在清单里");

        // ---- /api/config 的 skills 字段跟着变 ----
        JsonNode config = json(get(server, "/api/config"));
        check(config.path("skills").size() == 2, "config 的 skills 也跟着更新");

        // ---- 热加载后新会话能用上新技能 ----
        JsonNode session = json(post(server, "/api/sessions", "{}"));
        String sessionId = session.path("id").asText();
        JsonNode detail = json(get(server, "/api/sessions/" + sessionId));
        boolean systemHasSkill = false;
        for (JsonNode message : detail.path("messages")) {
            if ("system".equals(message.path("role").asText())
                    && message.path("content").asText().contains("web-review")) {
                systemHasSkill = true;
            }
        }
        check(systemHasSkill, "新会话的 system 提示带上了新技能清单");

        // ---- 删掉技能后 reload：必须真的消失 ----
        Files.delete(skillsDir.resolve("web-review").resolve("SKILL.md"));
        Files.delete(skillsDir.resolve("web-review"));
        JsonNode afterDelete = json(post(server, "/api/skills/reload", "{}"));
        check(afterDelete.path("skills").size() == 1, "删掉技能后 reload 只剩一个");
        check(findBy(afterDelete.path("skills"), "name", "web-review") == null,
                "被删的技能不再出现");
    }

    /**
     * 全局技能跨项目共享：{@code ~/.pureharness/skills} 对每个项目都生效，
     * 项目 {@code skills/} 里的同名技能可以覆盖它。
     * <p>
     * 这条是用户明确提的需求——"不管哪个项目空间，skills 都是共享的"。
     */
    private static void testGlobalSkillsShared(WebServer server, Path temp, Path globalRoot) throws Exception {
        System.out.println("⑦b 全局技能：跨项目共享 + 项目覆盖");

        Path globalSkills = Files.createDirectories(globalRoot.resolve("skills"));
        Files.createDirectories(globalSkills.resolve("global-helper"));
        Files.writeString(globalSkills.resolve("global-helper").resolve("SKILL.md"), """
                ---
                name: global-helper
                description: 所有项目都能用的技能。
                ---
                GLOBAL-BODY
                """);

        // 当前是 default 项目：全局技能要能出现
        JsonNode reloaded = json(post(server, "/api/skills/reload", "{}"));
        JsonNode helper = findBy(reloaded.path("skills"), "name", "global-helper");
        check(helper != null, "全局技能在当前项目可见");
        check(!reloaded.toString().contains("GLOBAL-BODY"), "全局技能正文也不下发");

        // 项目里有同名技能 → 项目覆盖全局
        Path projectSkills = Files.createDirectories(temp.resolve("skills"));
        Files.createDirectories(projectSkills.resolve("global-helper"));
        Files.writeString(projectSkills.resolve("global-helper").resolve("SKILL.md"), """
                ---
                name: global-helper
                description: 项目里的同名覆盖版本。
                ---
                PROJECT-BODY
                """);
        JsonNode overridden = json(post(server, "/api/skills/reload", "{}"));
        JsonNode replaced = findBy(overridden.path("skills"), "name", "global-helper");
        check(replaced != null && replaced.path("description").asText().contains("项目里的同名覆盖"),
                "项目同名技能覆盖全局技能");
        long sameName = 0;
        for (JsonNode skill : overridden.path("skills")) {
            if ("global-helper".equals(skill.path("name").asText())) {
                sameName++;
            }
        }
        check(sameName == 1, "同名技能只保留一份");

        // 换到另一个项目：全局技能仍然在（共享），项目覆盖版不在
        JsonNode created = json(post(server, "/api/projects",
                "{\"name\":\"skill-share\",\"rootPath\":\"" + temp.resolve("other-project") + "\"}"));
        String projectId = null;
        for (JsonNode project : created.path("projects")) {
            if ("skill-share".equals(project.path("name").asText())) {
                projectId = project.path("id").asText();
            }
        }
        check(projectId != null, "创建第二个项目");
        post(server, "/api/projects/" + projectId + "/open", "{}");
        JsonNode inOther = json(get(server, "/api/skills"));
        check(findBy(inOther.path("skills"), "name", "global-helper") != null,
                "换项目后全局技能依然可见（跨项目共享）");
        JsonNode sharedSkill = findBy(inOther.path("skills"), "name", "global-helper");
        check(sharedSkill != null
                        && sharedSkill.path("description").asText().contains("所有项目都能用"),
                "换项目后用的是全局版本，不是上个项目的覆盖版");

        // 收尾：切回 default，删掉临时项目里的覆盖技能，别影响后续用例
        post(server, "/api/projects/default/open", "{}");
        Files.delete(projectSkills.resolve("global-helper").resolve("SKILL.md"));
        Files.delete(projectSkills.resolve("global-helper"));
        post(server, "/api/skills/reload", "{}");
    }

    /**
     * 项目记忆：{@code GET /api/memory}。
     */
    private static void testMemoryPanel(WebServer server, Path temp) throws Exception {
        System.out.println("⑧ 项目记忆：AGENTS.md 读取与优先级");

        JsonNode none = json(get(server, "/api/memory"));
        check(none.path("projectId").asText().equals("default"), "GET /api/memory 带 projectId");
        check(!none.path("exists").asBoolean(), "没有 AGENTS.md 时 exists=false");
        check(none.path("content").asText().isEmpty(), "没有 AGENTS.md 时 content 为空");
        check(none.path("updatedAt").asLong() == 0, "没有 AGENTS.md 时 updatedAt=0");
        check(none.path("path").asText().endsWith("AGENTS.md"),
                "没有 AGENTS.md 时 path 指向预期位置");

        // ---- 写 AGENTS.md ----
        Path agents = temp.resolve("AGENTS.md");
        Files.writeString(agents, "# 项目规则\n- 用 JDK 17\n- 测试命令是 mvn test\n");
        JsonNode shared = json(get(server, "/api/memory"));
        check(shared.path("exists").asBoolean(), "写了 AGENTS.md 后 exists=true");
        check(shared.path("content").asText().contains("用 JDK 17"), "读到 AGENTS.md 内容");
        check(shared.path("updatedAt").asLong() > 0, "updatedAt 有值");
        check(shared.path("path").asText().endsWith("AGENTS.md"), "path 指向 AGENTS.md");

        // ---- 新会话的 system 里要有项目规则 ----
        JsonNode session = json(post(server, "/api/sessions", "{}"));
        String sessionId = session.path("id").asText();
        JsonNode detail = json(get(server, "/api/sessions/" + sessionId));
        boolean systemHasMemory = false;
        for (JsonNode message : detail.path("messages")) {
            if ("system".equals(message.path("role").asText())) {
                String content = message.path("content").asText();
                if (content.contains("项目规则（来自 AGENTS.md）")
                        && content.contains("用 JDK 17")) {
                    systemHasMemory = true;
                }
            }
        }
        check(systemHasMemory, "新会话的 system 提示带上了项目规则");

        // ---- AGENTS.local.md 优先 ----
        Path local = temp.resolve("AGENTS.local.md");
        Files.writeString(local, "LOCAL-ONLY-RULE\n");
        JsonNode localNode = json(get(server, "/api/memory"));
        check(localNode.path("content").asText().contains("LOCAL-ONLY-RULE"),
                "AGENTS.local.md 优先");
        check(!localNode.path("content").asText().contains("用 JDK 17"),
                "local 存在时不再读共享文件");
        check(localNode.path("path").asText().endsWith("AGENTS.local.md"),
                "path 指向 AGENTS.local.md");

        // ---- 老会话重进 runtime 时 system 会被刷新 ----
        // 先让这个会话有 runtime（跑一轮），再改 AGENTS.local.md，
        // 然后用 skills reload 把 runtime 清掉，下一轮就会重建 system
        postSse(server, "/api/sessions/" + sessionId + "/messages", "{\"content\":\"现在几点了？\"}");
        JsonNode beforeRefresh = json(get(server, "/api/sessions/" + sessionId));
        check(systemContent(beforeRefresh).contains("LOCAL-ONLY-RULE"),
                "老会话的 system 是旧规则");

        Files.writeString(local, "REFRESHED-RULE\n");
        post(server, "/api/skills/reload", "{}");
        // 再跑一轮：runtimeFor 重建 runtime → ensureSystem 换成新 system → 落盘
        postSse(server, "/api/sessions/" + sessionId + "/messages", "{\"content\":\"再问一次时间\"}");

        JsonNode refreshed = json(get(server, "/api/sessions/" + sessionId));
        String refreshedSystem = systemContent(refreshed);
        check(refreshedSystem.contains("REFRESHED-RULE"),
                "重建 runtime 后 system 用上了新规则");
        check(!refreshedSystem.contains("LOCAL-ONLY-RULE"),
                "旧规则被替换掉了，不是两份并存");
        check(countSystems(refreshed) == 1, "history 里只有一个 system（没有重复插入）");

        // ---- 清理，别影响后面的检查 ----
        Files.deleteIfExists(local);
        Files.deleteIfExists(agents);
    }

    /**
     * MCP 热加载：{@code POST /api/mcp/reload}。
     */
    private static void testMcpReload(WebServer server) throws Exception {
        System.out.println("⑨ MCP 热加载");

        HttpResponse<String> response = post(server, "/api/mcp/reload", "{}");
        check(response.statusCode() == 200, "POST /api/mcp/reload 返回 200");
        JsonNode node = json(response);
        check(node.path("reloaded").asBoolean(), "返回 reloaded=true");
        check(node.path("servers").isArray(), "返回 servers 数组");
        check(node.path("evictedRuntimes").isNumber(), "返回 evictedRuntimes");
        check(!node.path("configured").asBoolean(), "临时目录里没有 mcp.json");

        // 连按两次也不该炸
        HttpResponse<String> again = post(server, "/api/mcp/reload", "{}");
        check(again.statusCode() == 200, "连续 reload 也返回 200");
        check(json(again).path("servers").size() == 0, "仍然没有 server");
    }

    /**
     * 计划清单与用量：{@code /api/sessions/{id}/todos}、{@code /api/sessions/{id}/usage}、
     * {@code /api/usage}。
     */
    private static void testTodosAndUsage(WebServer server, Path temp, MockChatModel model)
            throws Exception {
        System.out.println("⑩ 计划清单 / 会话用量 / 项目用量");

        JsonNode session = json(post(server, "/api/sessions", "{}"));
        String sessionId = session.path("id").asText();

        // ---- 新会话：空清单 ----
        JsonNode empty = json(get(server, "/api/sessions/" + sessionId + "/todos"));
        check(empty.path("sessionId").asText().equals(sessionId), "todos 返回 sessionId");
        check(empty.path("todos").isArray(), "todos 返回数组");
        check(empty.path("todos").size() == 0, "新会话清单为空");

        // ---- 真的让模型调一次 todo：证明工具注册进了 runtime ----
        model.thenToolCall("call_todo", "todo",
                        "{\"items\":["
                                + "{\"id\":\"1\",\"text\":\"读代码\",\"status\":\"done\"},"
                                + "{\"id\":\"2\",\"text\":\"改代码\",\"status\":\"in_progress\"},"
                                + "{\"id\":\"3\",\"text\":\"跑测试\",\"status\":\"pending\"}]}")
                .thenReply("计划已经写好了。");
        String body = postSse(server, "/api/sessions/" + sessionId + "/messages",
                "{\"content\":\"帮我建个计划\"}");
        check(body.contains("event: run.end"), "写计划的会话跑完一轮");
        check(body.contains("\"name\":\"todo\""), "SSE 里出现 todo 工具调用");
        check(body.contains("计划清单"), "工具结果是格式化后的清单");

        JsonNode todos = json(get(server, "/api/sessions/" + sessionId + "/todos"));
        check(todos.path("todos").size() == 3, "读回三条待办");
        JsonNode first = todos.path("todos").get(0);
        check(first.path("id").asText().equals("1"), "第一条 id 对");
        check(first.path("text").asText().equals("读代码"), "第一条正文对");
        check(first.path("status").asText().equals("done"), "第一条状态是 done");
        check(todos.path("todos").get(1).path("status").asText().equals("in_progress"),
                "第二条状态是 in_progress");
        check(todos.path("todos").get(2).path("status").asText().equals("pending"),
                "第三条状态是 pending");

        // ---- 会话用量 ----
        JsonNode usage = json(get(server, "/api/sessions/" + sessionId + "/usage"));
        check(usage.path("sessionId").asText().equals(sessionId), "usage 返回 sessionId");
        check(usage.path("title").isTextual(), "usage 返回 title");
        check(usage.path("model").asText().equals("mock-web"), "usage 返回 model");
        check(usage.path("messageCount").asInt() > 0, "usage 返回 messageCount");
        // mock 模型不报 usage，各字段补 0
        check(usage.path("promptTokens").asLong() == 0, "mock 没有 promptTokens，补 0");
        check(usage.path("completionTokens").asLong() == 0, "mock 没有 completionTokens，补 0");
        check(usage.path("totalTokens").asLong() == 0, "mock 没有 totalTokens，补 0");
        check(usage.has("cachedTokens"), "usage 带 cachedTokens");

        // ---- 项目用量汇总 ----
        JsonNode project = json(get(server, "/api/usage"));
        check(project.path("model").asText().equals("mock-web"), "项目用量带 model");
        check(project.path("totals").isObject(), "项目用量有 totals");
        check(project.path("totals").has("promptTokens"), "totals 有 promptTokens");
        check(project.path("totals").has("completionTokens"), "totals 有 completionTokens");
        check(project.path("totals").has("cachedTokens"), "totals 有 cachedTokens");
        check(project.path("totals").has("totalTokens"), "totals 有 totalTokens");
        check(project.path("sessions").isArray(), "项目用量有 sessions 数组");
        int listed = json(get(server, "/api/sessions")).size();
        check(project.path("sessions").size() == listed,
                "sessions 覆盖当前项目所有会话（没有 usage 的也列出来）");
        boolean hasCurrent = false;
        for (JsonNode item : project.path("sessions")) {
            if (sessionId.equals(item.path("id").asText())) {
                hasCurrent = true;
                check(item.path("promptTokens").asLong() == 0, "汇总里的会话也补 0");
                check(item.has("messageCount"), "汇总里的会话有 messageCount");
            }
        }
        check(hasCurrent, "汇总里有刚建的会话");
        check(project.path("totals").path("sessionCount").asInt() == listed,
                "totals.sessionCount 等于会话数");

        // ---- 不存在的会话：404，不能 500 ----
        HttpResponse<String> missing = get(server, "/api/sessions/no-such-session/usage");
        check(missing.statusCode() == 404, "不存在的会话 usage 返回 404");
        HttpResponse<String> missingTodos = get(server, "/api/sessions/no-such-session/todos");
        check(missingTodos.statusCode() == 404, "不存在的会话 todos 返回 404");
        check(json(missingTodos).has("error"), "404 带 error 字段");
    }

    /**
     * 项目空间树与"无项目会话"：{@code GET /api/workspace}、
     * {@code POST /api/sessions} 的 {@code projectId} 三态。
     * <p>
     * 这一节是侧边栏的契约：项目按 lastOpenedAt 倒序分组，每个项目带自己的 sessions，
     * 另有 chats 一摞放 {@code projectId} 为 null 的通用对话，两边绝不重复。
     */
    private static void testWorkspaceTree(WebServer server, Path temp) throws Exception {
        System.out.println("⑪ 项目空间树 / 无项目会话");

        // ---- 结构 ----
        HttpResponse<String> response = get(server, "/api/workspace");
        check(response.statusCode() == 200, "GET /api/workspace 返回 200");
        JsonNode tree = json(response);
        check(tree.path("activeProjectId").isTextual(), "workspace 带 activeProjectId");
        check(tree.path("projects").isArray(), "workspace 有 projects 数组");
        check(tree.path("chats").isArray(), "workspace 有 chats 数组");

        JsonNode projects = tree.path("projects");
        check(projects.size() >= 2, "项目树里有两个项目（default + 项目B）");

        JsonNode firstProject = projects.get(0);
        check(firstProject.path("id").isTextual(), "项目项有 id");
        check(firstProject.path("name").isTextual(), "项目项有 name");
        check(firstProject.path("rootPath").isTextual(), "项目项有 rootPath");
        check(firstProject.path("createdAt").asLong() > 0, "项目项有 createdAt");
        check(firstProject.path("lastOpenedAt").asLong() > 0, "项目项有 lastOpenedAt");
        check(firstProject.path("sessions").isArray(), "项目项有 sessions 数组");

        // 项目按 lastOpenedAt 倒序
        boolean ordered = true;
        for (int i = 1; i < projects.size(); i++) {
            if (projects.get(i - 1).path("lastOpenedAt").asLong()
                    < projects.get(i).path("lastOpenedAt").asLong()) {
                ordered = false;
            }
        }
        check(ordered, "projects 按 lastOpenedAt 倒序");

        // ---- 每个项目的 sessions 和 /api/sessions 对得上（active 是 default）----
        String activeId = tree.path("activeProjectId").asText();
        check("default".equals(activeId), "收尾后 active 仍是 default");
        JsonNode defaultInTree = findBy(projects, "id", activeId);
        check(defaultInTree != null, "项目树里有 active 项目");
        int flatCount = json(get(server, "/api/sessions")).size();
        check(defaultInTree != null && defaultInTree.path("sessions").size() == flatCount,
                "active 项目的 sessions 与 /api/sessions 条数一致");

        boolean summariesCarryProjectId = true;
        for (JsonNode project : projects) {
            for (JsonNode session : project.path("sessions")) {
                if (!project.path("id").asText().equals(session.path("projectId").asText())) {
                    summariesCarryProjectId = false;
                }
            }
        }
        check(summariesCarryProjectId, "项目内的 summary 都带自己的 projectId");

        check(tree.path("chats").size() == 0, "还没有无项目会话时 chats 为空");

        // ---- POST /api/sessions {"projectId": null} → 无项目会话 ----
        JsonNode chatSession = json(post(server, "/api/sessions", "{\"projectId\":null}"));
        String chatId = chatSession.path("id").asText();
        check(!chatId.isBlank(), "显式 null 能建出会话");
        check(chatSession.path("projectId").isNull(), "新会话的 projectId 是 null");

        JsonNode afterChat = json(get(server, "/api/workspace"));
        JsonNode chats = afterChat.path("chats");
        check(chats.size() == 1, "无项目会话出现在 chats 里");
        check(chats.get(0).path("id").asText().equals(chatId), "chats 里就是刚建的那个");
        check(chats.get(0).path("projectId").isNull(), "chats 项的 projectId 是 null");

        boolean leaked = false;
        for (JsonNode project : afterChat.path("projects")) {
            if (hasSession(project.path("sessions"), chatId)) {
                leaked = true;
            }
        }
        check(!leaked, "无项目会话不出现在任何项目的 sessions 里");
        check(!hasSession(json(get(server, "/api/sessions")), chatId),
                "无项目会话不出现在 /api/sessions（只列当前项目）");

        // ---- "general" 也是无项目会话 ----
        JsonNode general = json(post(server, "/api/sessions", "{\"projectId\":\"general\"}"));
        check(general.path("projectId").isNull(), "\"general\" 也建出无项目会话");
        check(json(get(server, "/api/workspace")).path("chats").size() == 2,
                "chats 里有两个无项目会话");

        // ---- 空 body / 缺字段 → 跟着当前项目（老行为）----
        JsonNode plain = json(post(server, "/api/sessions", "{}"));
        check(activeId.equals(plain.path("projectId").asText()),
                "空 body 建出的是当前项目的会话");
        JsonNode byId = json(post(server, "/api/sessions", "{\"projectId\":\"default\"}"));
        check("default".equals(byId.path("projectId").asText()),
                "显式指定存在的 projectId 也能用");

        // ---- 不存在的项目 → 400 ----
        HttpResponse<String> missing = post(server, "/api/sessions",
                "{\"projectId\":\"p_does_not_exist\"}");
        check(missing.statusCode() == 400, "指定不存在的 projectId 返回 400");
        check(json(missing).has("error"), "400 带 error 字段");

        // ---- 无项目会话照样能跑：工具借用当前项目的工作区 ----
        String body = postSse(server, "/api/sessions/" + chatId + "/messages",
                "{\"content\":\"现在几点了？\"}");
        check(body.contains("event: run.start"), "无项目会话能开始 run");
        check(body.contains("event: run.end"), "无项目会话能正常结束（contextFor 回落成功）");

        // 跑完之后仍在 chats 里，没有因为 runtime 重建被挪进某个项目
        JsonNode finalTree = json(get(server, "/api/workspace"));
        check(hasSession(finalTree.path("chats"), chatId), "跑完一轮后仍在 chats 里");
        check(finalTree.path("chats").size() == 2, "chats 仍是两条，没多没少");
        check(json(get(server, "/api/sessions/" + chatId)).path("projectId").isNull(),
                "会话详情里的 projectId 仍是 null");
    }

    /** 取会话详情里那条 system 消息的正文；没有就返回空串。 */
    private static String systemContent(JsonNode detail) {
        for (JsonNode message : detail.path("messages")) {
            if ("system".equals(message.path("role").asText())) {
                return message.path("content").asText();
            }
        }
        return "";
    }

    /** 会话详情里有几条 system 消息。 */
    private static int countSystems(JsonNode detail) {
        int count = 0;
        for (JsonNode message : detail.path("messages")) {
            if ("system".equals(message.path("role").asText())) {
                count++;
            }
        }
        return count;
    }

    /** 按字段值在数组里找一个对象；找不到返回 null。 */
    private static JsonNode findBy(JsonNode array, String field, String value) {
        for (JsonNode item : array) {
            if (value.equals(item.path(field).asText())) {
                return item;
            }
        }
        return null;
    }

    private static boolean hasProject(JsonNode projects, String id) {
        for (JsonNode project : projects) {
            if (id.equals(project.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSession(JsonNode sessions, String id) {
        for (JsonNode session : sessions) {
            if (id.equals(session.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private static String jsonEscape(Path path) {
        return path.toAbsolutePath().normalize().toString().replace("\\", "\\\\");
    }

    private static HttpResponse<String> get(WebServer server, String path) throws Exception {
        return CLIENT.send(
                HttpRequest.newBuilder(URI.create(base(server) + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );
    }

    private static HttpResponse<String> post(WebServer server, String path, String body) throws Exception {
        return CLIENT.send(postRequest(server, path, body), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String postSse(WebServer server, String path, String body) throws Exception {
        return CLIENT.send(postRequest(server, path, body), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).body();
    }

    private static HttpRequest postRequest(WebServer server, String path, String body) {
        return HttpRequest.newBuilder(URI.create(base(server) + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
    }

    private static HttpResponse<java.io.InputStream> send(HttpRequest request) throws Exception {
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    private static JsonNode json(HttpResponse<String> response) throws Exception {
        return MAPPER.readTree(response.body());
    }

    private static String base(WebServer server) {
        return "http://localhost:" + server.port();
    }

    private static void check(boolean condition, String message) {
        if (condition) {
            passed++;
            System.out.println("   ✓ " + message);
        } else {
            failed++;
            System.out.println("   ✗ " + message);
        }
    }

    private static void deleteRecursively(Path path) throws Exception {
        if (path == null || !Files.exists(path)) return;
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (Exception ignored) {
                    // 自检收尾失败不改变结论
                }
            });
        }
    }
}
