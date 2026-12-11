package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.Workspace;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 按模式找文件。等价于 {@code find . -name "*.java"}，但只返回路径不读内容。
 * <p>
 * 典型用法：先 glob 出所有 {@code **}{@code /*.java}，再挑几个 fs_read 进去看。
 * 比一上来就 grep 整个目录便宜得多。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class FsGlobTool implements Tool {

    private static final int MAX_RESULTS = 200;

    private final Workspace workspace;

    public FsGlobTool(Workspace workspace) {
        this.workspace = workspace;
    }

    @Override
    public String name() {
        return "fs_glob";
    }

    @Override
    public String description() {
        return "按 glob 模式查找文件，返回匹配的路径列表（不读内容）。例如 **/*.java、src/**/*.xml。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("pattern", "glob 模式，例如 **/*.java 或 src/main/**/*.xml", true)
                .string("path", "在哪个目录下找，默认工作区根目录", false)
                .build();
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        String pattern = Args.require(args, "pattern");
        Path base = workspace.resolve(Args.str(args, "path", "."));

        if (!Files.isDirectory(base)) {
            throw new IllegalArgumentException("不是目录：" + workspace.relativize(base));
        }

        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        List<String> matched = new ArrayList<>();

        try (Stream<Path> stream = Files.walk(base)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> !p.toString().contains("/.git/"))
                    .filter(p -> matcher.matches(base.relativize(p)))
                    .forEach(p -> matched.add(workspace.relativize(p)));
        }

        matched.sort(Comparator.naturalOrder());

        StringBuilder sb = new StringBuilder();
        sb.append("匹配 ").append(matched.size()).append(" 个文件");
        if (matched.size() > MAX_RESULTS) {
            sb.append("，只显示前 ").append(MAX_RESULTS).append(" 个");
        }
        sb.append("：\n");
        matched.stream().limit(MAX_RESULTS).forEach(p -> sb.append(p).append('\n'));
        return sb.toString();
    }
}
