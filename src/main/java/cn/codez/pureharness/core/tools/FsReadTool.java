package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.Workspace;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 读文件。返回带行号的文本，方便模型说"第 42 行有问题"。
 * <p>
 * <b>为什么要 offset / limit</b>：一个 5000 行的文件全塞进上下文就是几万 token，
 * 一次就能把窗口吃掉一半。所以默认只读前 400 行，让模型自己决定要不要继续。
 * <p>
 * <b>为什么要有行号</b>：没有行号，模型只能说"在某个方法里"，你没法定位。
 * 有了行号，它就能说"第 128 行少了个分号"。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class FsReadTool implements Tool {

    private static final int DEFAULT_LIMIT = 400;
    private static final int MAX_LIMIT = 2000;
    private static final int MAX_LINE_LENGTH = 400;

    private final Workspace workspace;

    public FsReadTool(Workspace workspace) {
        this.workspace = workspace;
    }

    @Override
    public String name() {
        return "fs_read";
    }

    @Override
    public String description() {
        return "读取一个文本文件，返回带行号的内容。文件很长时用 offset/limit 分段读，不要一次读完。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("path", "文件路径，相对于工作区或工作区内的绝对路径", true)
                .integer("offset", "从第几行开始读，1 开始，默认 1", false)
                .integer("limit", "最多读多少行，默认 400，上限 2000", false)
                .build();
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        Path file = workspace.resolve(Args.require(args, "path"));

        if (!Files.exists(file)) {
            throw new IllegalArgumentException("文件不存在：" + workspace.relativize(file));
        }
        if (Files.isDirectory(file)) {
            throw new IllegalArgumentException("这是目录，不是文件：" + workspace.relativize(file)
                    + "（想列目录用 fs_glob）");
        }

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        int total = lines.size();

        int offset = Math.max(1, Args.integer(args, "offset", 1));
        int limit = Math.min(MAX_LIMIT, Math.max(1, Args.integer(args, "limit", DEFAULT_LIMIT)));
        int from = Math.min(offset - 1, total);
        int to = Math.min(from + limit, total);

        StringBuilder sb = new StringBuilder();
        sb.append(workspace.relativize(file)).append("  （共 ").append(total).append(" 行");
        if (from > 0 || to < total) {
            sb.append("，本次显示 ").append(from + 1).append('-').append(to);
            if (to < total) {
                sb.append("，还有 ").append(total - to).append(" 行，用 offset=").append(to + 1).append(" 继续");
            }
        }
        sb.append("）\n");

        for (int i = from; i < to; i++) {
            String line = lines.get(i);
            if (line.length() > MAX_LINE_LENGTH) {
                line = line.substring(0, MAX_LINE_LENGTH) + " …（本行过长已截断）";
            }
            sb.append(String.format("%5d| %s%n", i + 1, line));
        }
        return sb.toString();
    }
}
