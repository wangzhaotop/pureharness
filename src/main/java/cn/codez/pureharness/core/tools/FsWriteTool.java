package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.Workspace;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 写文件。会覆盖原内容，不存在的目录自动创建。
 * <p>
 * <b>这是最危险的工具</b>——模型能改你的代码。所以三条限制：
 * <ol>
 *   <li>只能在 {@link Workspace} 里写（防止 {@code ../../.ssh/authorized_keys}）</li>
 *   <li>不允许写 {@code .git} 目录（防止改历史）</li>
 *   <li>写之前把"覆盖"和"新建"说清楚，日志里能看见</li>
 * </ol>
 * <p>
 * 真实产品还会加"写前弹窗让人确认"。这里为了简单，只做前两条。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class FsWriteTool implements Tool {

    private final Workspace workspace;

    public FsWriteTool(Workspace workspace) {
        this.workspace = workspace;
    }

    @Override
    public String name() {
        return "fs_write";
    }

    @Override
    public String description() {
        return "写入文本文件，会覆盖原有内容，目录不存在会自动创建。只能在工作区内写。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("path", "文件路径，相对于工作区", true)
                .string("content", "要写入的完整内容", true)
                .build();
    }

    /** 会覆盖文件内容，最高风险——任何档位下都要问。 */
    @Override
    public Risk risk(Map<String, Object> arguments) {
        return Risk.HIGH;
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        Path file = workspace.resolve(Args.require(args, "path"));
        String content = Args.str(args, "content", "");

        if (file.toString().contains("/.git/")) {
            throw new IllegalArgumentException("不允许写 .git 目录：" + workspace.relativize(file));
        }
        if (Files.isDirectory(file)) {
            throw new IllegalArgumentException("这是一个目录，不能当文件写：" + workspace.relativize(file));
        }

        boolean existed = Files.exists(file);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);

        return (existed ? "已覆盖 " : "已新建 ") + workspace.relativize(file)
                + "（" + content.length() + " 字符）";
    }
}
