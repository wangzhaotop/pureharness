package cn.codez.pureharness.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 项目仓库。全部项目存在一个文件里，默认 {@code ~/.pureharness/projects.json}。
 * <p>
 * <b>为什么是单文件而不是一项目一个文件</b>：项目数量是个位数，而"当前打开哪个"
 * 必须和列表原子地一起改——分文件就得再维护一份 active 指针，等于多一个可能不一致的状态。
 * 一个文件写完就全对。
 * <p>
 * 文件形态：
 * <pre>
 * {
 *   "activeProjectId": "default",
 *   "projects": [
 *     {"id":"default","name":"pureharness","rootPath":"/Users/me/pureharness",
 *      "createdAt":1765500000000,"lastOpenedAt":1765500000000}
 *   ]
 * }
 * </pre>
 * <p>
 * <b>坏文件不能把服务带崩</b>：{@code projects.json} 是用户能手改的文件，
 * 也可能是上次写到一半断电留下的。读不出来就当空的重新开始——大不了丢项目列表，
 * 总比 Web 起不来强。默认项目每次启动都会补，所以最坏情况也只是"回到只有一个项目"。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
public final class ProjectStore {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 落盘用的临时后缀：先写它再改名，避免半截 JSON。 */
    private static final String TEMP_SUFFIX = ".tmp";

    private final Path file;

    /** 内存里的项目表，key 是 id，保持插入顺序（default 天然排在最前）。 */
    private final Map<String, Project> projects = new LinkedHashMap<>();

    private String activeProjectId;

    public ProjectStore() {
        this(defaultFile());
    }

    /**
     * 指定文件路径。
     * <p>
     * 自检靠它把数据写进临时目录，不碰用户真实的 {@code ~/.pureharness}。
     */
    public ProjectStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("file 不能为空");
        }
        this.file = file.toAbsolutePath().normalize();
        load();
    }

    /** {@code ~/.pureharness/projects.json}。 */
    public static Path defaultFile() {
        return Path.of(System.getProperty("user.home"), ".pureharness", "projects.json");
    }

    public Path file() {
        return file;
    }

    /**
     * 确保至少有一个默认项目，并且 active 指向一个真实存在的项目。
     * <p>
     * 三种情况都会补：文件不存在（第一次启动）、文件在但没有 default、
     * 文件坏了被当成空表。补完立刻落盘，这样下次启动读到的就是完整的。
     *
     * @param workspaceRoot 启动目录，注册成默认项目的根
     */
    public synchronized void ensureDefault(Path workspaceRoot) {
        if (workspaceRoot == null) {
            throw new IllegalArgumentException("workspaceRoot 不能为空");
        }
        boolean changed = false;
        if (!projects.containsKey(Project.DEFAULT_ID)) {
            Project fallback = Project.createDefault(workspaceRoot);
            // 放进文件时 default 排第一，方便人肉翻看；列表展示顺序由 list() 决定
            Map<String, Project> reordered = new LinkedHashMap<>();
            reordered.put(fallback.id(), fallback);
            reordered.putAll(projects);
            projects.clear();
            projects.putAll(reordered);
            changed = true;
        }
        if (activeProjectId == null || !projects.containsKey(activeProjectId)) {
            activeProjectId = Project.DEFAULT_ID;
            changed = true;
        }
        if (changed) {
            save();
        }
    }

    /** 所有项目：最近打开的排前面，default 永远垫底（它是兜底，不是常用项）。 */
    public synchronized List<Project> list() {
        List<Project> all = new ArrayList<>(projects.values());
        all.sort(Comparator
                .comparingInt((Project project) -> project.isDefault() ? 1 : 0)
                .thenComparing(Comparator.comparingLong(Project::lastOpenedAt).reversed()));
        return all;
    }

    /** 按 id 取项目；没有返回 {@code null}（"没找到"是正常状态，不该抛异常）。 */
    public synchronized Project get(String id) {
        return id == null ? null : projects.get(id);
    }

    /** 当前项目 id；一个项目都没有时返回 {@code null}。 */
    public synchronized String activeProjectId() {
        return activeProjectId;
    }

    /**
     * 当前项目。
     * <p>
     * active 指针理论上总是指向存在的项目（{@link #ensureDefault} 兜着），
     * 所以这里返回 null 只可能是"还没 ensureDefault 过"。
     */
    public synchronized Project active() {
        return activeProjectId == null ? null : projects.get(activeProjectId);
    }

    /**
     * 切到某个项目：更新它的 {@code lastOpenedAt} 并把 active 指过去。
     *
     * @throws IllegalArgumentException 项目不存在
     */
    public synchronized Project open(String id) {
        Project project = projects.get(id);
        if (project == null) {
            throw new IllegalArgumentException("项目不存在：" + id);
        }
        project.touchOpened();
        activeProjectId = project.id();
        save();
        return project;
    }

    /**
     * 新建项目。
     * <p>
     * 目录不存在就建（{@code Files.createDirectories}）——用户填的是"我想要个项目在这儿"，
     * 不是"我已经把目录准备好了"。已存在的目录照用，不覆盖里面任何东西。
     *
     * @throws IllegalArgumentException 名字为空、路径为空、或者目录建不出来
     */
    public synchronized Project create(String name, Path rootPath) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("项目名称不能为空");
        }
        if (rootPath == null) {
            throw new IllegalArgumentException("项目根目录不能为空");
        }
        Path root = rootPath.toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "创建项目目录失败：" + root + "（" + e.getMessage() + "）", e);
        }

        Project created = Project.create(name, root);
        projects.put(created.id(), created);
        activeProjectId = created.id();
        save();
        return created;
    }

    /**
     * 落盘。先写临时文件再改名，同文件系统内改名是原子的。
     *
     * @throws RuntimeException 磁盘写失败，消息里带完整路径
     */
    public synchronized void save() {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("activeProjectId", activeProjectId);
        List<Map<String, Object>> items = new ArrayList<>(projects.size());
        for (Project project : projects.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", project.id());
            item.put("name", project.name());
            item.put("rootPath", project.rootPath().toString());
            item.put("createdAt", project.createdAt());
            item.put("lastOpenedAt", project.lastOpenedAt());
            items.add(item);
        }
        wire.put("projects", items);

        Path temp = file.resolveSibling(file.getFileName() + TEMP_SUFFIX);
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), wire);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new RuntimeException("保存项目列表失败：" + file + "（" + e.getMessage() + "）", e);
        }
    }

    // ===== 内部实现 =====

    /**
     * 读盘。任何问题都降级成"空列表"，绝不让构造函数抛出去——
     * 上层（WebServer）在构造函数里就会调它，抛了就是服务起不来。
     */
    private void load() {
        if (!Files.isRegularFile(file)) {
            return;   // 第一次启动，正常情况
        }
        Map<String, Object> wire;
        try {
            wire = MAPPER.readValue(file.toFile(), new TypeReference<Map<String, Object>>() {
            });
        } catch (IOException e) {
            System.err.println("[项目] " + file + " 读不出来，按空列表处理：" + e.getMessage());
            return;
        }

        if (wire.get("projects") instanceof List<?> rawProjects) {
            for (Object raw : rawProjects) {
                Project project = parse(raw);
                if (project != null) {
                    projects.put(project.id(), project);
                }
            }
        }
        // active 指向一个不存在的项目（手改坏了 / 项目被删了）就当没设，ensureDefault 会补
        String active = text(wire.get("activeProjectId"));
        activeProjectId = active != null && projects.containsKey(active) ? active : null;
    }

    /** 单条记录的解析：字段缺了就用兜底值，实在没法用（没 id）就丢掉这一条。 */
    private static Project parse(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        String id = text(map.get("id"));
        if (id == null || id.isBlank()) {
            return null;
        }
        String path = text(map.get("rootPath"));
        if (path == null || path.isBlank()) {
            return null;
        }
        Path root;
        try {
            root = Path.of(path);
        } catch (RuntimeException e) {
            System.err.println("[项目] 跳过路径不合法的项目 " + id + "：" + path);
            return null;
        }
        String name = text(map.get("name"));
        if (name == null || name.isBlank()) {
            // 名字丢了拿目录名顶上，总比整条记录作废强
            Path fileName = root.toAbsolutePath().normalize().getFileName();
            name = fileName == null ? root.toString() : fileName.toString();
        }
        long createdAt = number(map.get("createdAt"), 0L);
        long lastOpenedAt = number(map.get("lastOpenedAt"), createdAt);
        try {
            return new Project(id, name, root, createdAt, lastOpenedAt);
        } catch (RuntimeException e) {
            System.err.println("[项目] 跳过解析失败的项目 " + id + "：" + e.getMessage());
            return null;
        }
    }

    private static String text(Object value) {
        return value instanceof String s ? s : null;
    }

    private static long number(Object value, long fallback) {
        return value instanceof Number n ? n.longValue() : fallback;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件删不掉不影响这次保存的结论，下一次写会覆盖它
        }
    }
}
