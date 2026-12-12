package cn.codez.pureharness.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * 项目级记忆：读项目根目录下的 {@code AGENTS.md}。
 * <p>
 * <b>为什么要有它</b>：会话历史是"这次聊了什么"，技能是"怎么做一类事"，
 * 而 {@code AGENTS.md} 是"这个项目的规矩"——用什么包管理器、测试怎么跑、
 * 哪些目录别碰、命名风格是什么。这些内容每个会话都要用到，
 * 但让用户每次重贴一遍显然不现实，所以跟着项目走、进 system 提示。
 * <p>
 * <b>为什么有 {@code AGENTS.local.md}</b>：{@code AGENTS.md} 通常是提交进仓库、
 * 团队共享的；但"我的机器上用的是 JDK 21 而不是 17"这种话不该推给别人。
 * {@code AGENTS.local.md} 优先读，且约定加到 {@code .gitignore}——同一条规则，
 * 既能共享又能本地覆盖。这是 Claude Code / Cursor 一脉的通行做法。
 * <p>
 * <b>为什么限 32KB</b>：这个文件是**无条件**注入 system 的，每轮请求都要付一次钱。
 * 用户很容易把整个架构文档贴进来，那样每轮多几万 token，比对话本身还贵。
 * 截断比报错好——超出的部分用户看不见，但至少不会被一个手滑写大的文件搞到不可用。
 * <p>
 * <b>不缓存内容</b>：{@link #content()} 每次都读盘。文件很小（几十 KB），
 * 而缓存会带来"改了 AGENTS.md 却要重启才生效"的困惑，不值得。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
public final class ProjectMemory {

    /** 优先读取的文件名：本地覆盖优先于团队共享。 */
    public static final String LOCAL_FILE = "AGENTS.local.md";

    /** 共享的规则文件名。 */
    public static final String SHARED_FILE = "AGENTS.md";

    /**
     * 注入上限，约 32KB。
     * <p>
     * 按字节还是按字符？这里按<b>字符</b>算（{@link String#length()}），
     * 因为上下文预算是 token，而中文一个字约等于一到两个 token，
     * 按字节截断会把一个汉字砍成半个——读回来就是乱码。
     */
    public static final int MAX_CHARS = 32 * 1024;

    /** 截断后追加的提示，让模型知道内容不完整。 */
    private static final String TRUNCATED_MARK = "\n\n…（内容超过 " + MAX_CHARS + " 字符，已截断）";

    private final Path projectRoot;

    /**
     * @param projectRoot 项目根目录，{@code AGENTS.md} 就放在它下面
     */
    public ProjectMemory(Path projectRoot) {
        if (projectRoot == null) {
            throw new IllegalArgumentException("projectRoot 不能为空");
        }
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    /**
     * 有没有可用的记忆文件。
     * <p>
     * 两个都查：{@code local} 存在就用它；否则看 {@code AGENTS.md}。
     * 目录不存在、权限不足都算"没有"，这里不该抛异常——
     * 一个可选的配置文件不该让服务起不来。
     */
    public boolean exists() {
        return resolve() != null;
    }

    /**
     * 实际生效的那个文件：{@link #LOCAL_FILE} 优先，否则 {@link #SHARED_FILE}。
     * <p>
     * 每次现查而不是构造时定死：用户可能在会话进行中新建或删掉
     * {@code AGENTS.local.md}，那样下次请求就该换文件。
     */
    private Path resolve() {
        Path local = projectRoot.resolve(LOCAL_FILE);
        if (Files.isRegularFile(local)) {
            return local;
        }
        Path shared = projectRoot.resolve(SHARED_FILE);
        return Files.isRegularFile(shared) ? shared : null;
    }

    /**
     * 文件内容，最多 {@value #MAX_CHARS} 字符。
     * <p>
     * 文件不存在、读失败、内容全是空白，一律返回空串——调用方只需要判
     * {@code isBlank()}，不用处理三种"没有"。
     */
    public String content() {
        Path target = resolve();
        if (target == null) {
            return "";
        }
        String text;
        try {
            text = Files.readString(target, StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[memory] 读取 " + target + " 失败：" + e.getMessage());
            return "";
        }
        if (text.isBlank()) {
            return "";
        }
        if (text.length() > MAX_CHARS) {
            return text.substring(0, safeCut(text, MAX_CHARS)) + TRUNCATED_MARK;
        }
        return text;
    }

    /**
     * 把截断位置往前挪一格，避开代理对（emoji 这类字符占两个 char）。
     * <p>
     * 直接切在代理对中间会留下一个孤立的 high surrogate，序列化出去就是
     * {@code U+FFFD} 乱码。挪一格只丢一个 emoji，换来整段文本可读。
     */
    private static int safeCut(String text, int limit) {
        if (limit <= 0) {
            return 0;
        }
        if (limit < text.length() && Character.isHighSurrogate(text.charAt(limit - 1))) {
            return limit - 1;
        }
        return limit;
    }

    /** 实际读取的那个文件的路径（文件不存在时是 {@code AGENTS.md} 的位置）。 */
    public Path path() {
        Path target = resolve();
        return target == null ? projectRoot.resolve(SHARED_FILE) : target;
    }

    /** 文件的最后修改时间（毫秒）；文件不存在返回 0。UI 靠它显示"规则多久没更新了"。 */
    public long updatedAt() {
        Path target = resolve();
        if (target == null) {
            return 0L;
        }
        try {
            return Files.getLastModifiedTime(target).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    /** 给日志和 UI 用的可读时间；没有文件时返回空串。 */
    public String updatedAtText() {
        long millis = updatedAt();
        if (millis <= 0) {
            return "";
        }
        return Session.formatTime(millis);
    }

    /** 项目根目录，方便调用方拼别的路径。 */
    public Path projectRoot() {
        return projectRoot;
    }

    /**
     * 拼进 system 提示的片段；没有内容时返回空串。
     * <p>
     * 标题里写 {@code AGENTS.md} 而不是文件名本身：不管读的是
     * {@code AGENTS.local.md} 还是 {@code AGENTS.md}，对模型来说都是
     * "这个项目的规则"，点名具体文件反而会让它以为自己该去读那个路径。
     */
    public String promptSection() {
        String text = content();
        if (text.isBlank()) {
            return "";
        }
        return "\n\n项目规则（来自 AGENTS.md）：\n" + text;
    }

    @Override
    public String toString() {
        return "ProjectMemory[" + path() + (exists() ? " ✓" : " ✗") + "]";
    }

    /** 只给调试用的时间戳，不进提示。 */
    public String updatedAtIso() {
        long millis = updatedAt();
        return millis <= 0 ? "" : Instant.ofEpochMilli(millis).toString();
    }
}
