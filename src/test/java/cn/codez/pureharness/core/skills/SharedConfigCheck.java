package cn.codez.pureharness.core.skills;

import cn.codez.pureharness.mcp.McpManager;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 全局 + 项目两层配置的验收。
 * <p>
 * 这个自检要证明的事只有一句：<b>启动一次应用，不管切到哪个项目，
 * 全局技能和全局 MCP 都还在；项目里的同名项覆盖全局。</b>
 * <p>
 * 之所以单独拎出来，是因为它横跨 {@link SkillRegistry} 和 {@link McpManager}，
 * 而这两个类各自的自检只测自己那一层，测不到"两层合并"这件事。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
public final class SharedConfigCheck {

    private static int passed;
    private static int failed;

    private SharedConfigCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pureharness-shared");
        try {
            run(temp);
        } finally {
            deleteTree(temp);
        }
        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void run(Path temp) throws Exception {
        System.out.println("SharedConfigCheck —— 全局技能 / MCP 是否跨项目共享");

        Path global = temp.resolve("global");
        Path projectA = temp.resolve("proj-a");
        Path projectB = temp.resolve("proj-b");
        Files.createDirectories(global.resolve("skills"));
        Files.createDirectories(projectA.resolve("skills"));
        Files.createDirectories(projectB.resolve("skills"));

        // ========== ① 全局技能对所有项目可见 ==========
        System.out.println("① 全局技能");
        write(global.resolve("skills/global-helper/SKILL.md"),
                "---\nname: global-helper\ndescription: 所有项目共享\n---\n全局正文\n");

        SkillRegistry a = SkillRegistry.loadAll(List.of(
                global.resolve("skills"), projectA.resolve("skills")));
        SkillRegistry b = SkillRegistry.loadAll(List.of(
                global.resolve("skills"), projectB.resolve("skills")));

        check("项目 A 能看到全局技能", a.require("global-helper") != null);
        check("项目 B 也能看到同一个全局技能", b.require("global-helper") != null);
        check("两个项目看到的是同一份正文",
                a.require("global-helper").body().equals(b.require("global-helper").body()));

        // ========== ② 项目技能只属于自己 ==========
        System.out.println("② 项目技能隔离");
        write(projectA.resolve("skills/only-a/SKILL.md"),
                "---\nname: only-a\ndescription: 只在 A\n---\nA 的正文\n");

        a.reload();
        b.reload();
        check("A 有全局 + only-a", a.size() == 2);
        check("B 只有全局", b.size() == 1);

        // ========== ③ 同名时项目覆盖全局 ==========
        System.out.println("③ 同名覆盖");
        write(projectA.resolve("skills/global-helper/SKILL.md"),
                "---\nname: global-helper\ndescription: A 改写过\n---\nA 的版本\n");
        a.reload();

        check("同名技能只剩一份", a.all().stream()
                .filter(skill -> "global-helper".equals(skill.name())).count() == 1);
        check("生效的是项目版本", a.require("global-helper").body().contains("A 的版本"));
        check("B 仍然用全局版本",
                b.require("global-helper").body().contains("全局正文"));

        // ========== ④ 项目目录不存在也不崩 ==========
        System.out.println("④ 缺目录容错");
        Path projectC = temp.resolve("proj-c");   // 连目录都没建
        SkillRegistry c = SkillRegistry.loadAll(List.of(
                global.resolve("skills"), projectC.resolve("skills")));
        check("项目没建 skills/ 时只有全局技能", c.size() == 1);
        check("仍然能读到全局技能", c.require("global-helper") != null);

        // ========== ⑤ MCP：全局 server 对所有项目可见 ==========
        System.out.println("⑤ 全局 MCP");
        // 用不存在的命令：连接会立刻失败，但 server 条目仍然进配置表。
        // 我们要验的是"合并"而不是"连通"，别拿真 server 换 30 秒超时。
        write(global.resolve("mcp.json"), """
                {"mcpServers": {"shared": {"command": "pureharness-no-such-binary"}}}
                """);
        McpManager mcpA = McpManager.loadAll(List.of(
                global.resolve("mcp.json"), projectA.resolve("mcp.json")), null);
        McpManager mcpB = McpManager.loadAll(List.of(
                global.resolve("mcp.json"), projectB.resolve("mcp.json")), null);
        try {
            check("项目 A 配到了全局 server", serverNames(mcpA).contains("shared"));
            check("项目 B 也配到了全局 server", serverNames(mcpB).contains("shared"));
            check("status 报告 configured", Boolean.TRUE.equals(mcpA.status().get("configured")));
            check("status 列出两个候选配置路径",
                    ((List<?>) mcpA.status().get("configPaths")).size() == 2);
        } finally {
            mcpA.close();
            mcpB.close();
        }

        // ========== ⑥ MCP：项目覆盖同名 server ==========
        System.out.println("⑥ MCP 同名覆盖");
        write(projectA.resolve("mcp.json"), """
                {"mcpServers": {"shared": {"command": "pureharness-no-such-binary", "args": ["a-version"]}}}
                """);
        McpManager merged = McpManager.loadAll(List.of(
                global.resolve("mcp.json"), projectA.resolve("mcp.json")), null);
        try {
            check("同名 server 只有一份", serverNames(merged).stream()
                    .filter("shared"::equals).count() == 1);
        } finally {
            merged.close();
        }

        // ========== ⑦ 只有项目配置时也正常 ==========
        System.out.println("⑦ 没有全局配置");
        McpManager onlyProject = McpManager.loadAll(List.of(
                temp.resolve("no-such-global.json"), projectA.resolve("mcp.json")), null);
        try {
            check("全局文件缺失不影响项目配置",
                    serverNames(onlyProject).contains("shared"));
        } finally {
            onlyProject.close();
        }
    }

    private static List<String> serverNames(McpManager manager) {
        Object servers = manager.status().get("servers");
        if (!(servers instanceof List<?> list)) {
            return List.of();
        }
        return list.stream()
                .filter(item -> item instanceof java.util.Map<?, ?>)
                .map(item -> String.valueOf(((java.util.Map<?, ?>) item).get("name")))
                .toList();
    }

    private static void write(Path file, String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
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

    private static void deleteTree(Path root) {
        try (var stream = Files.walk(root)) {
            stream.sorted((a, b) -> b.getNameCount() - a.getNameCount())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (Exception ignored) {
                            // 临时目录清理失败不影响结论
                        }
                    });
        } catch (Exception ignored) {
            // 同上
        }
    }
}
