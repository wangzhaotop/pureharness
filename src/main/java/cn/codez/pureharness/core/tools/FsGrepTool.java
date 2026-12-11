package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.Workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * 按正则搜索文件内容。返回 {@code 文件:行号: 内容}。
 * <p>
 * 这是"大项目里找东西"的主力工具。模型想知道 {@code ChatModel} 在哪定义，
 * 不用把 30 个文件全读一遍——grep 一下就有答案，只花几十 token。
 * <p>
 * 结果有上限：命中太多时只返回前 N 条，并告诉模型"还有多少"。不然一个
 * {@code .*} 就能把上下文撑爆。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class FsGrepTool implements Tool {

    private static final int MAX_HITS = 100;
    private static final int MAX_LINE_LENGTH = 300;
    private static final long MAX_FILE_BYTES = 2L * 1024 * 1024;

    private final Workspace workspace;

    public FsGrepTool(Workspace workspace) {
        this.workspace = workspace;
    }

    @Override
    public String name() {
        return "fs_grep";
    }

    @Override
    public String description() {
        return "按正则搜索文件内容，返回 文件:行号: 内容。找某个类/方法/字符串定义在哪时用它，比逐个读文件便宜得多。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("pattern", "Java 正则表达式，例如 class ChatModel", true)
                .string("path", "在哪个目录下搜，默认工作区根目录", false)
                .string("glob", "只搜匹配的文件，例如 **/*.java，默认所有文本文件", false)
                .build();
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        String regex = Args.require(args, "pattern");
        Path base = workspace.resolve(Args.str(args, "path", "."));
        String glob = Args.str(args, "glob", "**/*");

        if (!Files.isDirectory(base)) {
            throw new IllegalArgumentException("不是目录：" + workspace.relativize(base));
        }

        Pattern pattern;
        try {
            pattern = Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("正则不合法：" + e.getDescription());
        }

        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
        List<String> hits = new ArrayList<>();
        int total = 0;

        try (Stream<Path> stream = Files.walk(base)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> !p.toString().contains("/.git/"))
                    .filter(p -> matcher.matches(base.relativize(p)))
                    .toList();

            for (Path file : files) {
                for (String hit : grepFile(file, pattern)) {
                    total++;
                    if (hits.size() < MAX_HITS) {
                        hits.add(hit);
                    }
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("命中 ").append(total).append(" 处");
        if (total > MAX_HITS) {
            sb.append("，只显示前 ").append(MAX_HITS).append(" 处（请把 pattern 写得更具体）");
        }
        sb.append("：\n");
        hits.forEach(hit -> sb.append(hit).append('\n'));
        return sb.toString();
    }

    private List<String> grepFile(Path file, Pattern pattern) {
        List<String> result = new ArrayList<>();
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                return result;   // 跳过二进制或超大文件
            }
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (pattern.matcher(line).find()) {
                    String shown = line.length() > MAX_LINE_LENGTH
                            ? line.substring(0, MAX_LINE_LENGTH) + "…"
                            : line;
                    result.add(workspace.relativize(file) + ":" + (i + 1) + ": " + shown.strip());
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 读不了就跳过（二进制文件、权限问题），不该让整次搜索失败
        }
        return result;
    }
}
