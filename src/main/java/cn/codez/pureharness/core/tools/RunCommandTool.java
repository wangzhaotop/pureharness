package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.Workspace;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 跑一条只读命令。两道闸门，缺一不可。
 * <p>
 * <b>闸门一：不走 shell</b>
 * <p>
 * 命令被手动切成 token 数组，交给 {@link ProcessBuilder} 直接执行，
 * 中间没有 {@code /bin/sh}。
 * <p>
 * 如果走 shell，{@code ls; rm -rf ~} 里第一个 token 是合法的 {@code ls}，
 * 白名单检查能过，然后 shell 会把后面那句也执行了。
 * <b>白名单挡不住 shell 注入——唯一可靠的办法是不给它 shell。</b>
 * <p>
 * 不走 shell 的代价：{@code |} {@code >} {@code &&} 这些都不工作。想要管道，
 * 就得自己实现，或者老老实实多调几次工具。
 * <p>
 * <b>闸门二：命令白名单</b>
 * <p>
 * 只放行只读命令。{@code rm} {@code mv} {@code chmod} {@code curl} 一律拒绝——
 * 改文件有专门的 {@code fs_write}，不需要模型自己拼命令。
 * <p>
 * {@code git} 单独处理：只允许 {@code status/log/diff/show/branch/remote}，
 * 不允许 {@code push/reset/clean/checkout}。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class RunCommandTool implements Tool {

    /** 只读命令白名单。 */
    private static final Set<String> ALLOWED = Set.of(
            "ls", "find", "wc", "head", "tail", "cat", "grep", "rg",
            "pwd", "tree", "du", "file", "stat", "echo", "date",
            "sort", "uniq", "cut", "basename", "dirname", "which");

    /** 有子命令的命令：只放行只读的子命令。 */
    private static final Map<String, Set<String>> ALLOWED_SUB = Map.of(
            "git", Set.of("status", "log", "diff", "show", "branch", "remote", "rev-parse", "ls-files"));

    /**
     * 危险参数：会让"只读命令"变成"执行任意命令"或"写文件"。
     * <p>
     * <b>这是白名单的最大漏洞。</b>白名单只检查第一个 token，所以
     * <pre>
     * find . -name '*.txt' -exec rm {} \;
     * </pre>
     * 第一个 token 是合法的 {@code find}，能过检查——然后 {@code find} 自己
     * 把 {@code rm} 拉起来执行了。实测能删掉文件。
     * <p>
     * 同类还有：{@code -delete} 直接删、{@code -fprint} 写文件、
     * {@code sort -o} 写文件、{@code date -s} 改系统时间。
     * <p>
     * 结论：<b>白名单不是安全边界，只是减少攻击面。</b>真要把不可信的命令跑起来，
     * 得上容器、只读挂载、独立用户。
     */
    private static final Map<String, Set<String>> DANGEROUS_FLAGS = Map.of(
            "find", Set.of("-exec", "-execdir", "-ok", "-okdir", "-delete",
                    "-fprint", "-fprint0", "-fls", "-fprintf"),
            "sort", Set.of("-o", "--output"),
            "tree", Set.of("-o"),
            "date", Set.of("-s", "--set"),
            "rg", Set.of("--pre"));

    private static final int TIMEOUT_SECONDS = 30;
    private static final int MAX_OUTPUT_CHARS = 8000;

    private final Workspace workspace;

    public RunCommandTool(Workspace workspace) {
        this.workspace = workspace;
    }

    @Override
    public String name() {
        return "run_command";
    }

    @Override
    public String description() {
        return "在工作区目录下执行一条只读命令（ls/find/wc/grep/git status 等），返回输出。"
                + "不支持管道和重定向，需要多个步骤就分多次调用。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("command", "完整命令，例如 find . -name '*.java' | 不支持 | 符号", true)
                .build();
    }

    /**
     * 白名单之外还有参数黑名单、路径限制等等，但都不够硬。
     * 真正可靠的那道闸是"问用户一句"。
     * <p>
     * 标 MEDIUM 而不是 HIGH：白名单已经限制了能跑什么，剩下主要是"看"的风险
     * （比如 {@code find /} 能扫到工作区外的文件）。所以"自主模式"下放行它、
     * 但每条命令进日志——真正需要盯的是 {@code fs_write}。
     */
    @Override
    public Risk risk(Map<String, Object> arguments) {
        return Risk.MEDIUM;
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        String command = Args.require(args, "command");
        List<String> tokens = tokenize(command);
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("命令为空");
        }

        checkAllowed(tokens);

        ProcessBuilder builder = new ProcessBuilder(tokens)
                .directory(workspace.root().toFile())
                .redirectErrorStream(true);   // stderr 合到 stdout，模型只看一个流就够了

        Process process = builder.start();
        String output;
        try (InputStream in = process.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            return "错误：命令超过 " + TIMEOUT_SECONDS + " 秒还没结束，已强制终止";
        }

        String trimmed = output.strip();
        if (trimmed.isEmpty()) {
            return "（命令没有输出，退出码 " + process.exitValue() + "）";
        }
        if (trimmed.length() > MAX_OUTPUT_CHARS) {
            return trimmed.substring(0, MAX_OUTPUT_CHARS)
                    + "\n…（输出过长，已截断，共 " + trimmed.length() + " 字符）";
        }
        return trimmed;
    }

    /** 白名单检查。注意这里检查的是切好的 token，不是原始字符串。 */
    private static void checkAllowed(List<String> tokens) {
        String command = tokens.get(0);

        Set<String> subCommands = ALLOWED_SUB.get(command);
        if (subCommands != null) {
            if (tokens.size() < 2 || !subCommands.contains(tokens.get(1))) {
                throw new IllegalArgumentException(
                        "git 只允许这些子命令：" + subCommands + "，你给的是："
                                + (tokens.size() > 1 ? tokens.get(1) : "(无)"));
            }
        } else if (!ALLOWED.contains(command)) {
            throw new IllegalArgumentException(
                    "命令不在白名单里：" + command + "。允许的有：" + ALLOWED);
        }

        // 第二个闸门：连合法命令的危险参数也要拦
        Set<String> dangerous = DANGEROUS_FLAGS.get(command);
        if (dangerous != null) {
            for (String token : tokens) {
                if (dangerous.contains(token)) {
                    throw new IllegalArgumentException(
                            command + " 的参数 " + token
                                    + " 可以执行任意命令或写文件，已拒绝。需要改文件请用 fs_write。");
                }
            }
        }
    }

    /**
     * 手动分词：按空白切，但尊重单引号和双引号。
     * <p>
     * {@code find . -name "*.java"} 要切成 {@code [find, ., -name, *.java]}，
     * 不能把引号也带进去。
     */
    private static List<String> tokenize(String command) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;

        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("引号没有闭合：" + command);
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }
}
