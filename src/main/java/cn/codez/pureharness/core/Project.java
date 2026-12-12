package cn.codez.pureharness.core;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 一个项目 = 一个根目录 + 一个名字。会话、技能、MCP 配置都以它划界。
 * <p>
 * <b>为什么要有它</b>：之前整个 harness 只有一个工作区，就是进程启动目录。
 * 想同时处理两个仓库，只能开两个进程、两份 {@code ~/.pureharness}——
 * 而它们其实可以共用一个数据目录，只要会话能记住"我属于哪个项目"。
 * <p>
 * <b>id 为什么不是路径</b>：路径会变（改目录名、换机器），id 不会。
 * 所以 id 单独生成，{@code rootPath} 只是一个可变属性；
 * 会话引用 id，项目搬家不会把历史聊丢。
 * <p>
 * <b>默认项目固定叫 {@value #DEFAULT_ID}</b>：老版本存的会话没有 projectId 字段，
 * 读回来一律归到它名下，这样升级不需要写迁移脚本。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
public final class Project {

    /** 默认项目的固定 id。首次启动把工作区注册成它，旧会话也归它。 */
    public static final String DEFAULT_ID = "default";

    /** id 里的时间部分：精确到秒，人一眼能看出项目什么时候建的。 */
    private static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** id 里的随机尾巴，避免同一秒连建两个项目撞车。 */
    private static final char[] ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private static final int ID_SUFFIX_LENGTH = 4;

    private final String id;
    private final String name;

    /**
     * 项目根目录（绝对、已 normalize）。
     * <p>
     * 所有文件工具、技能目录、{@code mcp.json} 都从它派生，
     * 所以这里 normalize 一次，后面 {@link Workspace} 再收一次口。
     */
    private final Path rootPath;

    private final long createdAt;

    /** 最后一次被打开的时间；列表按它排"最近项目"。 */
    private long lastOpenedAt;

    public Project(String id, String name, Path rootPath, long createdAt, long lastOpenedAt) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("项目 id 不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("项目名称不能为空");
        }
        if (rootPath == null) {
            throw new IllegalArgumentException("项目根目录不能为空");
        }
        this.id = id.strip();
        this.name = name.strip();
        this.rootPath = rootPath.toAbsolutePath().normalize();
        this.createdAt = createdAt;
        // lastOpenedAt 缺失（老文件 / 新建）时退回 createdAt，免得列表里出现 1970
        this.lastOpenedAt = lastOpenedAt > 0 ? lastOpenedAt : createdAt;
    }

    /**
     * 造一个新项目（只在内存里，等 {@code ProjectStore.save()} 才落盘）。
     *
     * @throws IllegalArgumentException 名字为空
     */
    public static Project create(String name, Path rootPath) {
        long now = System.currentTimeMillis();
        return new Project(newId(), name, rootPath, now, now);
    }

    /**
     * 默认项目：id 固定，名字取根目录的末级名字。
     * <p>
     * 根目录是 {@code /} 这类没有末级名字的路径时，用整条路径当名字——
     * 名字只是给人看的，不值得为它报错。
     */
    public static Project createDefault(Path workspaceRoot) {
        if (workspaceRoot == null) {
            throw new IllegalArgumentException("workspaceRoot 不能为空");
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();
        Path fileName = root.getFileName();
        String name = fileName == null ? root.toString() : fileName.toString();
        if (name.isBlank()) {
            name = root.toString();
        }
        long now = System.currentTimeMillis();
        return new Project(DEFAULT_ID, name, root, now, now);
    }

    /** 新项目 id，形如 {@code p_20261213-101500-k3f9}。 */
    public static String newId() {
        StringBuilder suffix = new StringBuilder(ID_SUFFIX_LENGTH);
        for (int i = 0; i < ID_SUFFIX_LENGTH; i++) {
            suffix.append(ID_CHARS[ThreadLocalRandom.current().nextInt(ID_CHARS.length)]);
        }
        return "p_" + LocalDateTime.now().format(ID_TIME) + "-" + suffix;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public Path rootPath() {
        return rootPath;
    }

    public long createdAt() {
        return createdAt;
    }

    public long lastOpenedAt() {
        return lastOpenedAt;
    }

    /** 是默认项目吗？旧会话归属判定、UI 上"不能删"都用得上。 */
    public boolean isDefault() {
        return DEFAULT_ID.equals(id);
    }

    /** 标记"刚被打开过"。切项目时调一次，落盘由 {@code ProjectStore} 负责。 */
    public void touchOpened() {
        this.lastOpenedAt = System.currentTimeMillis();
    }

    @Override
    public String toString() {
        return "Project[" + id + " " + name + " → " + rootPath + "]";
    }
}
