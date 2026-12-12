package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.FsEditTool;
import cn.codez.pureharness.core.tools.FsGlobTool;
import cn.codez.pureharness.core.tools.FsGrepTool;
import cn.codez.pureharness.core.tools.FsReadTool;
import cn.codez.pureharness.core.tools.FsWriteTool;
import cn.codez.pureharness.core.tools.RunCommandTool;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 文件工具和命令工具的验收。
 * <p>
 * 重点不是"能读能写"，而是<b>越界和注入必须被挡住</b>——
 * 这两件事一旦漏了，把工具交给模型就等于把机器交出去。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class ToolsCheck {

    private static int passed;
    private static int failed;

    private ToolsCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pureharness-tools");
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
        // 准备一个假项目
        Files.createDirectories(temp.resolve("src/main"));
        Files.writeString(temp.resolve("src/main/Alpha.java"),
                "public class Alpha {\n  void hello() {\n    System.out.println(\"hi\");\n  }\n}\n");
        Files.writeString(temp.resolve("src/main/Beta.java"),
                "public class Beta {\n  // TODO 待实现\n}\n");
        Files.writeString(temp.resolve("README.md"), "# 假项目\n");

        Workspace workspace = new Workspace(temp);
        System.out.println("ToolsCheck —— 文件工具 + 命令工具");
        System.out.println("临时工作区：" + temp);
        System.out.println();

        // ========== ① 沙箱越界 ==========
        System.out.println("① 路径越界必须拒绝");
        try {
            workspace.resolve("../../etc/passwd");
            check("越界路径应该抛异常", false);
        } catch (IllegalArgumentException e) {
            check("越界被拦住", true);
            System.out.println("   " + e.getMessage());
        }
        check("工作区内的正常路径放行",
                workspace.resolve("src/main/Alpha.java").startsWith(temp));

        // ========== ② fs_read ==========
        System.out.println();
        System.out.println("② fs_read");
        FsReadTool read = new FsReadTool(workspace);
        String alpha = read.execute(Map.of("path", "src/main/Alpha.java"));
        System.out.println(indent(alpha));
        check("带行号", alpha.contains("    1| public class Alpha"));
        check("报告总行数", alpha.contains("共 5 行"));

        String partial = read.execute(Map.of("path", "src/main/Alpha.java", "offset", 2, "limit", 2));
        check("offset/limit 生效", partial.contains("    2|") && !partial.contains("    4|"));
        check("提示还有多少行", partial.contains("还有"));

        try {
            read.execute(Map.of("path", "src/main/Nope.java"));
            check("读不存在的文件应该报错", false);
        } catch (IllegalArgumentException e) {
            check("文件不存在给出可读错误", e.getMessage().contains("文件不存在"));
        }

        // ========== ③ fs_glob ==========
        System.out.println();
        System.out.println("③ fs_glob");
        FsGlobTool glob = new FsGlobTool(workspace);
        String javaFiles = glob.execute(Map.of("pattern", "**/*.java"));
        System.out.println(indent(javaFiles));
        check("找到两个 java 文件", javaFiles.contains("Alpha.java") && javaFiles.contains("Beta.java"));
        check("不包含 md 文件", !javaFiles.contains("README.md"));

        // ========== ④ fs_grep ==========
        System.out.println();
        System.out.println("④ fs_grep");
        FsGrepTool grep = new FsGrepTool(workspace);
        String todo = grep.execute(Map.of("pattern", "TODO", "glob", "**/*.java"));
        System.out.println(indent(todo));
        check("命中 TODO", todo.contains("Beta.java:2:"));
        check("没误伤其它文件", !todo.contains("Alpha.java"));

        // ========== ⑤ fs_write ==========
        System.out.println();
        System.out.println("⑤ fs_write");
        FsWriteTool write = new FsWriteTool(workspace);
        String created = write.execute(Map.of("path", "out/deep/Note.txt", "content", "你好"));
        System.out.println("   " + created);
        check("自动建目录并写入", Files.exists(temp.resolve("out/deep/Note.txt")));
        check("内容正确", Files.readString(temp.resolve("out/deep/Note.txt")).equals("你好"));

        try {
            write.execute(Map.of("path", "../escape.txt", "content", "x"));
            check("写出工作区应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("写出工作区被拒", true);
        }

        // ========== ⑤b fs_edit 精确替换 ==========
        System.out.println();
        System.out.println("⑤b fs_edit");
        FsEditTool edit = new FsEditTool(workspace);

        // 唯一命中 → 正常替换
        String replaced = edit.execute(Map.of(
                "path", "README.md",
                "old_string", "# 假项目",
                "new_string", "# 假项目（已编辑）"));
        System.out.println("   " + replaced);
        check("唯一命中完成替换", Files.readString(temp.resolve("README.md"))
                .equals("# 假项目（已编辑）\n"));
        check("报文说明替换处数", replaced.contains("已替换 1 处"));

        // 0 次命中 → 拒绝，且一字不改
        try {
            edit.execute(Map.of("path", "README.md",
                    "old_string", "根本没有这句", "new_string", "x"));
            check("0 次命中应该报错", false);
        } catch (IllegalArgumentException e) {
            check("0 次命中被拒且提示原因", e.getMessage().contains("未命中"));
            check("0 次命中没改文件", Files.readString(temp.resolve("README.md"))
                    .contains("假项目"));
        }

        // 多次命中 + 不 replace_all → 拒绝，不改
        Files.writeString(temp.resolve("two.txt"), "ab ab ab");
        try {
            edit.execute(Map.of("path", "two.txt", "old_string", "ab", "new_string", "X"));
            check("多次命中不 replace_all 应该报错", false);
        } catch (IllegalArgumentException e) {
            check("多次命中被拒并报出次数", e.getMessage().contains("命中 3 次"));
            check("多次命中没改文件", Files.readString(temp.resolve("two.txt"))
                    .equals("ab ab ab"));
        }

        // replace_all=true → 全部替换
        String all = edit.execute(Map.of("path", "two.txt",
                "old_string", "ab", "new_string", "X", "replace_all", true));
        System.out.println("   " + all);
        check("replace_all 全替换", Files.readString(temp.resolve("two.txt"))
                .equals("X X X"));
        check("报文报替换 3 处", all.contains("已替换 3 处"));

        // new_string 里带 $ 和 \ 不能被当成转义
        Files.writeString(temp.resolve("dollar.txt"), "price: 5");
        edit.execute(Map.of("path", "dollar.txt",
                "old_string", "price: 5", "new_string", "price: $5\\n"));
        check("$ 和反斜杠按字面写入", Files.readString(temp.resolve("dollar.txt"))
                .equals("price: $5\\n"));

        // ========== ⑥ run_command 白名单 ==========
        System.out.println();
        System.out.println("⑥ run_command 白名单");
        RunCommandTool run = new RunCommandTool(workspace);
        String ls = run.execute(Map.of("command", "ls"));
        System.out.println(indent(ls));
        check("ls 放行", ls.contains("README.md"));

        try {
            run.execute(Map.of("command", "rm -rf src"));
            check("rm 应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("rm 被白名单拦住", true);
            System.out.println("   " + e.getMessage().substring(0, Math.min(60, e.getMessage().length())) + "…");
        }

        try {
            run.execute(Map.of("command", "git push origin main"));
            check("git push 应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("git push 被拦住", true);
        }

        // ========== ⑦ 不走 shell：分号无效 ==========
        System.out.println();
        System.out.println("⑦ 不走 shell，注入符号只是普通参数");
        String echoed = run.execute(Map.of("command", "echo hi; rm -rf src"));
        System.out.println("   " + echoed);
        check("分号后面的内容没被执行", echoed.contains("hi; rm -rf src"));
        check("src 目录还在", Files.exists(temp.resolve("src/main/Alpha.java")));

        // ========== ⑨ 合法命令 + 危险参数 ==========
        System.out.println();
        System.out.println("⑨ 白名单命令的危险参数（find -exec 能拉起任意命令）");
        Path victim = temp.resolve("victim.txt");
        Files.writeString(victim, "别删我");

        try {
            run.execute(Map.of("command", "find . -name '*.txt' -exec rm {} ;"));
            check("find -exec 应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("find -exec 被拦住", true);
            System.out.println("   " + e.getMessage());
        }
        check("victim.txt 还在", Files.exists(victim));

        try {
            run.execute(Map.of("command", "find . -name '*.txt' -delete"));
            check("find -delete 应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("find -delete 被拦住", true);
        }
        check("victim.txt 依然在", Files.exists(victim));

        try {
            run.execute(Map.of("command", "sort -o victim.txt README.md"));
            check("sort -o 应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("sort -o（写文件）被拦住", true);
        }

        // ========== ⑧ 引号分词 ==========
        System.out.println();
        System.out.println("⑧ 引号内的空格不被切开");
        String found = run.execute(Map.of("command", "find . -name \"*.md\""));
        System.out.println(indent(found));
        check("find 正常返回", found.contains("README.md"));
    }

    private static String indent(String text) {
        return text.lines().limit(4)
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
