package cn.codez.pureharness.core.skills;

import cn.codez.pureharness.core.Tool;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Skills 验收。
 * <p>
 * 重点不是“能读文件”，而是三件事：
 * <ul>
 *   <li>L1 manifest 只含元数据，绝不能把正文带进去</li>
 *   <li>L2 正文、L3 附件都必须由显式工具调用加载</li>
 *   <li>skill_read 不能越出技能目录</li>
 * </ul>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class SkillsCheck {

    private static int passed;
    private static int failed;

    private SkillsCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pureharness-skills");
        try {
            run(temp);
        } finally {
            deleteRecursively(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void run(Path temp) throws Exception {
        Path skillsDir = temp.resolve("skills");
        Path reviewDir = skillsDir.resolve("code-review");
        Files.createDirectories(reviewDir.resolve("references"));
        Files.writeString(reviewDir.resolve("SKILL.md"), """
                ---
                name: code-review
                description: 审查代码变更，按严重程度给出问题清单。
                triggers: [review, 评审, 检查设计]
                ---
                # 代码评审
                BODY-MARKER
                需要更细的检查项时，读 references/checklist.md。
                """);
        Files.writeString(reviewDir.resolve("references/checklist.md"), "CHECKLIST-MARKER\n");

        Files.writeString(skillsDir.resolve("report.md"), """
                ---
                name: report
                description: 生成结构化周报。
                triggers:
                  - 周报
                  - 报告
                ---
                # 报告
                REPORT-BODY
                """);
        Files.writeString(skillsDir.resolve("README.md"), "这个文件不应该被当成技能。\n");
        Files.writeString(temp.resolve("secret.md"), "SHOULD-NOT-BE-READ");

        SkillRegistry registry = SkillRegistry.load(skillsDir);
        System.out.println("SkillsCheck —— 渐进式披露 + 路径沙箱");
        System.out.println("技能目录：" + skillsDir);
        System.out.println();

        // ========== ① 加载与 L1 ==========
        System.out.println("① 加载与 L1 manifest");
        check("加载两个技能", registry.size() == 2);
        String manifest = registry.manifest();
        System.out.println(indent(manifest));
        check("manifest 含 code-review", manifest.contains("code-review"));
        check("manifest 含 report", manifest.contains("report"));
        check("manifest 含触发词", manifest.contains("review") && manifest.contains("周报"));
        check("manifest 不含正文 BODY-MARKER", !manifest.contains("BODY-MARKER"));
        check("manifest 不含正文 REPORT-BODY", !manifest.contains("REPORT-BODY"));
        check("README.md 被跳过", registry.list().stream()
                .noneMatch(skill -> skill.name().equalsIgnoreCase("README")));
        check("promptSection 带说明头", registry.promptSection().contains("可用技能"));
        check("promptSection 也不含正文", !registry.promptSection().contains("BODY-MARKER"));

        // ========== ② L2 skill_view ==========
        System.out.println();
        System.out.println("② L2：skill_view 按需加载正文");
        SkillViewTool view = new SkillViewTool(registry);
        String review = view.execute(Map.of("name", "code-review"));
        System.out.println(indent(review));
        check("返回正文", review.contains("BODY-MARKER"));
        check("列出附件", review.contains("references/checklist.md"));
        check("不直接返回附件内容", !review.contains("CHECKLIST-MARKER"));

        String report = view.execute(Map.of("name", "report"));
        check("扁平技能也能加载", report.contains("REPORT-BODY"));
        check("扁平技能提示没有附件", report.contains("（没有附件）"));

        // ========== ③ L3 skill_read ==========
        System.out.println();
        System.out.println("③ L3：skill_read 按需读附件");
        SkillReadTool read = new SkillReadTool(registry);
        String checklist = read.execute(Map.of(
                "name", "code-review",
                "path", "references/checklist.md"));
        check("读到附件内容", checklist.contains("CHECKLIST-MARKER"));

        try {
            read.execute(Map.of("name", "code-review", "path", "../../secret.md"));
            check("路径穿越应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("路径穿越被拦住", e.getMessage().contains("超出技能目录"));
            System.out.println("   " + e.getMessage());
        }

        try {
            read.execute(Map.of("name", "report", "path", "anything.md"));
            check("扁平技能读附件应该报错", false);
        } catch (IllegalArgumentException e) {
            check("扁平技能提示没有附件目录", e.getMessage().contains("没有附件目录"));
        }

        try {
            read.execute(Map.of("name", "code-review", "path", "references/nope.md"));
            check("不存在的附件应该报错", false);
        } catch (IllegalArgumentException e) {
            check("缺附件给出可读错误", e.getMessage().contains("附件不存在"));
        }

        // ========== ④ 工具与匹配 ==========
        System.out.println();
        System.out.println("④ 工具注册与触发词匹配");
        List<String> toolNames = registry.tools().stream().map(Tool::name).toList();
        check("注册 skills_list", toolNames.contains("skills_list"));
        check("注册 skill_view", toolNames.contains("skill_view"));
        check("注册 skill_read", toolNames.contains("skill_read"));

        check("大小写不敏感查找", registry.require("CODE-REVIEW").name().equals("code-review"));
        check("触发词命中 review", registry.match("帮我 review 这段代码") != null);
        check("无关输入不命中", registry.match("今天天气怎么样") == null);

        try {
            registry.require("nope");
            check("缺技能应该报错", false);
        } catch (IllegalArgumentException e) {
            check("缺技能列出可用清单", e.getMessage().contains("可用")
                    && e.getMessage().contains("code-review"));
        }

        // ========== ⑤ 空目录 / 缺目录 ==========
        System.out.println();
        System.out.println("⑤ 空目录与缺目录");
        Path empty = temp.resolve("empty-skills");
        Files.createDirectories(empty);
        SkillRegistry emptyRegistry = SkillRegistry.load(empty);
        check("空目录 manifest 为空", emptyRegistry.manifest().isBlank());
        check("空目录工具仍可注册", emptyRegistry.tools().size() == 3);
        check("缺目录不抛异常", SkillRegistry.load(temp.resolve("no-such")).isEmpty());
    }

    private static String indent(String text) {
        return text.lines().limit(6)
                .map(line -> "   " + line)
                .reduce((a, b) -> a + "\n" + b)
                .orElse("   （空）");
    }

    private static void deleteRecursively(Path path) {
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {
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
