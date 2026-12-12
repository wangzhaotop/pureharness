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
import java.util.regex.Pattern;

/**
 * 精确替换编辑。把文件里的一段原文 {@code old_string} 换成 {@code new_string}。
 * <p>
 * <b>为什么不做"模糊替换"</b>：模型给的 old_string 往往只有几个字符，如果只替换
 * 第一个命中的，它可能改错地方，而且你自己根本看不出来。所以这里卡死两条：
 * <ol>
 *   <li>匹配 <b>0 次</b> → 拒绝，一字不改（说明 old_string 抄错了，或者文件已经变了）</li>
 *   <li>匹配 <b>多次</b> 且没传 {@code replace_all} → 拒绝，报出命中次数，
 *       逼模型多给点上下文把匹配变唯一</li>
 * </ol>
 * 只有命中恰好 1 次，或者明确要求全部替换，才动手。<b>宁可报错，不可乱改。</b>
 * <p>
 * <b>这是会改文件的操作</b>，风险等级 {@link Risk#HIGH}，默认要经过审批。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class FsEditTool implements Tool {

    private final Workspace workspace;

    public FsEditTool(Workspace workspace) {
        this.workspace = workspace;
    }

    @Override
    public String name() {
        return "fs_edit";
    }

    @Override
    public String description() {
        return "精确文本替换。把文件中唯一匹配的 old_string 换成 new_string。"
                + "改已有文件优先用它，而不是整篇重写。old_string 未命中或命中多次都会拒绝。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("path", "文件路径，相对于工作区", true)
                .string("old_string", "要被替换的原文，必须在文件中唯一匹配", true)
                .string("new_string", "替换后的新文本，可以留空表示删除", true)
                .bool("replace_all", "true 时替换全部命中，默认 false（要求唯一）", false)
                .build();
    }

    /** 会改文件内容，最高风险——任何档位下都要问。 */
    @Override
    public Risk risk(Map<String, Object> arguments) {
        return Risk.HIGH;
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        Path file = workspace.resolve(Args.require(args, "path"));
        String oldString = Args.require(args, "old_string");
        String newString = Args.str(args, "new_string", "");
        boolean replaceAll = Args.bool(args, "replace_all", false);

        if (!Files.exists(file)) {
            throw new IllegalArgumentException("文件不存在：" + workspace.relativize(file));
        }
        if (Files.isDirectory(file)) {
            throw new IllegalArgumentException("这是目录，不能编辑：\"" + workspace.relativize(file)
                    + "\"（想改内容先用 fs_read 看，或换目标文件）");
        }
        if (file.toString().contains("/.git/")) {
            throw new IllegalArgumentException("不允许编辑 .git 目录：" + workspace.relativize(file));
        }

        String content = Files.readString(file, StandardCharsets.UTF_8);

        // 用 split 数命中次数。old_string 是字面量，必须 Pattern.quote 转义，
        // 否则里面出现正则特殊字符（比如 "a.b"）会数错。
        int matches = content.split(Pattern.quote(oldString), -1).length - 1;

        if (matches == 0) {
            throw new IllegalArgumentException(
                    "old_string 未命中（0 次），未做任何修改。请检查原文是否抄错，或文件是否已变更。");
        }
        if (matches > 1 && !replaceAll) {
            throw new IllegalArgumentException("old_string 命中 " + matches + " 次，存在歧义，拒绝修改。"
                    + "请多给些上下文让它唯一，或传 replace_all=true 明确全部替换。");
        }

        // replace 是字面量替换，但 new_string 里的 $ 和 \ 在 Java 里是替换语法，
        // 用 quoteReplacement 转义，避免模型给的文本被当成转义序列。
        String updated = replaceAll
                ? content.replace(oldString, newString)
                : content.replaceFirst(Pattern.quote(oldString),
                        java.util.regex.Matcher.quoteReplacement(newString));

        Files.writeString(file, updated, StandardCharsets.UTF_8);

        return "已替换 " + (replaceAll ? matches : 1) + " 处 → " + workspace.relativize(file);
    }
}
