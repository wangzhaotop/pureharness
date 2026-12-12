package cn.codez.pureharness.core.skills;

import cn.codez.pureharness.core.Tool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 技能注册表：扫描目录、解析 SKILL.md、提供 L1 清单和 L2/L3 按需读取。
 * <p>
 * 支持两种磁盘形态：
 * <pre>
 * skills/
 * ├── code-review/
 * │   ├── SKILL.md          # 标准形态，可以带 references/scripts
 * │   └── references/checklist.md
 * └── report.md             # 扁平形态，没有附件目录
 * </pre>
 * <b>渐进式披露的边界在这里：</b>{@link #manifest()} 只吐 name + description，
 * 正文永远不在 L1；{@link #readFile} 只允许读技能目录内的文件。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class SkillRegistry {

    /** L1 清单最多列这么多技能，避免系统提示被技能名撑爆。 */
    private static final int MAX_MANIFEST = 30;

    /** 单个 description 在清单里的长度上限。 */
    private static final int MAX_DESCRIPTION = 160;

    /** 附件读取上限，防止把大文件塞进上下文。 */
    private static final int MAX_FILE_BYTES = 300_000;

    private final List<Path> roots;
    private final List<Skill> skills = new ArrayList<>();

    /**
     * 来自项目层的技能名（小写）。全局层扫描时同名会被移出，项目层扫描时加入。
     * <p>
     * 单独存一份而不是靠 {@code dir} 反推：扁平 {@code skills/x.md} 的 {@code dir}
     * 是 {@code null}，只靠路径判断不出它在哪一层。
     */
    private final Set<String> projectSkills = new HashSet<>();

    private SkillRegistry(List<Path> roots) {
        this.roots = roots == null
                ? List.of()
                : roots.stream()
                        .filter(path -> path != null)
                        .map(path -> path.toAbsolutePath().normalize())
                        .toList();
    }

    /** 单目录：技能目录不存在时返回空注册表，不报错。 */
    public static SkillRegistry load(Path root) {
        return loadAll(root == null ? List.of() : List.of(root));
    }

    /**
     * 多目录：按顺序扫描，<b>后面的覆盖前面的</b>。
     * <p>
     * Web 端用它实现“全局技能 + 项目技能”：先全局（{@code ~/.pureharness/skills}），
     * 再项目（{@code <project>/skills}）。同名技能以项目里的为准——
     * 项目要能改写某条通用规则，而不必换名字。
     */
    public static SkillRegistry loadAll(List<Path> roots) {
        SkillRegistry registry = new SkillRegistry(roots);
        registry.reload();
        return registry;
    }

    /**
     * 重新扫描磁盘：先清空，再按 {@link #load} 的同一套规则重扫。
     * <p>
     * <b>为什么要清空</b>：用户删掉的技能必须真的消失。只做增量的话，
     * 内存里会留着已经在磁盘上不存在的技能，模型调 {@code skill_view} 就读到
     * 一个"幽灵技能"，然后对着不存在的正文瞎编。
     * <p>
     * 整个方法加锁：Web 端 reload 和会话正在读 {@link #manifest()} 可能同时发生，
     * 边清空边遍历会抛 {@code ConcurrentModificationException}。
     * <p>
     * <b>注意</b>：已经发出去的 system 提示不会自动变——调用方（{@code WebServer}）
     * 得把缓存的 SessionRuntime 丢掉，下次进会话才会用新清单重建 system。
     */
    public synchronized void reload() {
        skills.clear();
        projectSkills.clear();
        for (Path root : roots) {
            scan(root);
        }
        skills.sort(Comparator.comparing(Skill::name));
    }

    /** 扫一个目录。目录不存在是正常情况（没有全局技能 / 项目没建 skills）。 */
    private void scan(Path root) {
        if (root == null || !Files.isDirectory(root)) {
            return;
        }
        // 这一层是全局还是项目：最后一个 root 是项目层（见 loadAll 的约定）
        boolean projectLayer = !roots.isEmpty() && root.equals(roots.get(roots.size() - 1));
        try (Stream<Path> stream = Files.list(root)) {
            List<Path> entries = stream.sorted().toList();
            for (Path entry : entries) {
                if (Files.isDirectory(entry)) {
                    Path file = entry.resolve("SKILL.md");
                    if (Files.isRegularFile(file)) {
                        add(parse(read(file), entry, entry.getFileName().toString()), projectLayer);
                    }
                } else if (Files.isRegularFile(entry)
                        && entry.getFileName().toString().endsWith(".md")
                        && !"README.md".equalsIgnoreCase(entry.getFileName().toString())) {
                    String fileName = entry.getFileName().toString();
                    String fallback = fileName.substring(0, fileName.length() - 3);
                    add(parse(read(entry), null, fallback), projectLayer);
                }
            }
        } catch (IOException e) {
            System.err.println("[skills] 读取技能目录失败：" + root + "：" + e.getMessage());
        }
    }

    /**
     * 加入一个技能。同名时<b>后扫到的覆盖先扫到的</b>。
     * <p>
     * 先全局、后项目，所以项目里的同名技能会顶掉全局那条——这是刻意的：
     * 项目应该能改写通用规则，而不是被迫换名字。
     *
     * @param projectLayer 这条技能是不是来自项目层（{@code <project>/skills}）
     */
    private void add(Skill skill, boolean projectLayer) {
        if (skill == null || skill.name() == null || skill.name().isBlank()) {
            return;
        }
        skills.removeIf(existing -> existing.name().equalsIgnoreCase(skill.name()));
        skills.add(skill);
        if (projectLayer) {
            projectSkills.add(skill.name().toLowerCase(Locale.ROOT));
        } else {
            projectSkills.remove(skill.name().toLowerCase(Locale.ROOT));
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[skills] 读取 " + file + " 失败：" + e.getMessage());
            return "";
        }
    }

    /**
     * 极简 frontmatter 解析，不引 YAML 依赖。支持：
     * <pre>
     * name: code-review
     * description: 审查代码变更
     * triggers: review, 评审
     * # 或者
     * triggers:
     *   - review
     *   - 评审
     * </pre>
     */
    static Skill parse(String raw, Path dir, String fallbackName) {
        String name = fallbackName == null ? "" : fallbackName;
        StringBuilder description = new StringBuilder();
        List<String> triggers = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        String[] lines = raw.split("\\R", -1);
        int index = 0;

        if (lines.length > 0 && lines[0].strip().equals("---")) {
            index = 1;
            String lastKey = null;
            boolean triggerList = false;
            for (; index < lines.length; index++) {
                String line = lines[index];
                String trimmed = line.strip();
                if (trimmed.equals("---")) {
                    index++;
                    break;
                }
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (triggerList && trimmed.startsWith("- ")) {
                    addTrigger(triggers, trimmed.substring(2));
                    continue;
                }
                if ((line.startsWith(" ") || line.startsWith("\t")) && lastKey != null) {
                    if ("description".equals(lastKey) && !trimmed.isEmpty()) {
                        description.append(' ').append(trimmed);
                    }
                    continue;
                }
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    lastKey = null;
                    triggerList = false;
                    continue;
                }
                String key = line.substring(0, colon).strip();
                String value = line.substring(colon + 1).strip();
                lastKey = key;
                switch (key) {
                    case "name" -> {
                        if (!value.isBlank()) {
                            name = value;
                        }
                        triggerList = false;
                    }
                    case "description" -> {
                        description = new StringBuilder(value);
                        triggerList = false;
                    }
                    case "triggers" -> {
                        triggers.clear();
                        triggerList = value.isBlank();
                        if (!value.isBlank()) {
                            parseTriggerLine(value, triggers);
                        }
                    }
                    default -> triggerList = false;
                }
            }
        }
        for (; index < lines.length; index++) {
            body.append(lines[index]).append('\n');
        }
        String finalName = name == null || name.isBlank() ? fallbackName : name;
        return new Skill(finalName == null ? "" : finalName,
                description.toString().strip(),
                List.copyOf(triggers),
                body.toString().strip(),
                dir);
    }

    private static void parseTriggerLine(String value, List<String> triggers) {
        String cleaned = value.strip();
        if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        for (String item : cleaned.split("[,，]")) {
            addTrigger(triggers, item);
        }
    }

    private static void addTrigger(List<String> triggers, String value) {
        String cleaned = value.trim().replaceAll("^[\"']|[\"']$", "").strip();
        if (!cleaned.isBlank()) {
            triggers.add(cleaned);
        }
    }

    // ============================================================
    // L1 清单
    // ============================================================

    /**
     * L1：只包含名称、描述、触发词。**永远不含正文。**
     * 这是注入系统提示的内容，每个技能约 20-50 token。
     */
    public synchronized String manifest() {
        if (skills.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < skills.size(); i++) {
            if (i >= MAX_MANIFEST) {
                out.append("- …还有 ").append(skills.size() - MAX_MANIFEST)
                        .append(" 个技能未列出，用 skills_list 查看\n");
                break;
            }
            Skill skill = skills.get(i);
            out.append("- ").append(skill.name()).append(": ")
                    .append(clip(skill.description(), MAX_DESCRIPTION));
            if (!skill.triggers().isEmpty()) {
                out.append("（触发：").append(String.join("/", skill.triggers())).append("）");
            }
            out.append('\n');
        }
        return out.toString().strip();
    }

    /** 拼进系统提示的片段；空注册表返回空串。 */
    public synchronized String promptSection() {
        String manifest = manifest();
        if (manifest.isBlank()) {
            return "";
        }
        return "\n\n可用技能（先看描述；需要时用 skill_view 加载完整说明）：\n" + manifest;
    }

    // ============================================================
    // L2 / L3
    // ============================================================

    /** 按名查找，大小写不敏感。找不到时把可用技能列出来，方便模型自愈。 */
    public synchronized Skill require(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("缺少技能名");
        }
        for (Skill skill : skills) {
            if (skill.name().equalsIgnoreCase(name.strip())) {
                return skill;
            }
        }
        List<String> names = skills.stream().map(Skill::name).toList();
        throw new IllegalArgumentException("技能不存在：" + name
                + (names.isEmpty() ? "（当前没有加载任何技能）" : "。可用：" + String.join(", ", names)));
    }

    /** 技能目录里的附件清单，只列路径，不读内容。 */
    public List<String> files(Skill skill) {
        if (skill == null || skill.dir() == null || !Files.isDirectory(skill.dir())) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(skill.dir())) {
            return stream.filter(Files::isRegularFile)
                    .filter(file -> !file.equals(skill.dir().resolve("SKILL.md")))
                    .map(file -> skill.dir().relativize(file).toString().replace('\\', '/'))
                    .sorted()
                    .limit(50)
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * L3：读技能目录里的附件。路径必须落在技能目录内——这是和
     * {@code Workspace} 同一套沙箱逻辑，防止 {@code ../../.ssh/id_rsa}。
     */
    public String readFile(String skillName, String relativePath) {
        Skill skill = require(skillName);
        if (skill.dir() == null) {
            throw new IllegalArgumentException("技能 " + skill.name()
                    + " 是扁平 .md，没有附件目录");
        }
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("缺少附件路径");
        }
        Path base = skill.dir().toAbsolutePath().normalize();
        Path file = base.resolve(relativePath).normalize();
        if (!file.startsWith(base)) {
            throw new IllegalArgumentException("路径超出技能目录：" + relativePath);
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("附件不存在：" + relativePath);
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IllegalArgumentException("附件太大（超过 "
                        + MAX_FILE_BYTES + " 字节）：" + relativePath);
            }
            return "文件：" + relativePath + "\n\n"
                    + Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("读取附件失败：" + e.getMessage(), e);
        }
    }

    // ============================================================
    // 查询与工具
    // ============================================================

    public synchronized List<Skill> list() {
        return List.copyOf(skills);
    }

    /**
     * 全部技能，不可变快照。
     * <p>
     * 和 {@link #list()} 是同一份数据，多这个名字是为了让 Web 端的
     * {@code GET /api/skills} 读起来更像"取全集"而不是"取列表"——
     * 返回 {@code List.copyOf} 是为了调用方在遍历时不会踩到 {@link #reload()} 的清空。
     */
    public synchronized List<Skill> all() {
        return List.copyOf(skills);
    }

    public synchronized int size() {
        return skills.size();
    }

    public synchronized boolean isEmpty() {
        return skills.isEmpty();
    }

    /** 主技能目录（项目目录优先，没有就是全局目录）。UI 展示用。 */
    public Path root() {
        return roots.isEmpty() ? null : roots.get(roots.size() - 1);
    }

    /**
     * 技能来自哪一层：{@code global}（{@code ~/.pureharness/skills}，所有项目共享）
     * 还是 {@code project}（项目根目录的 {@code skills/}）。
     * <p>
     * 判定方式是看 {@code dir} 落在哪个根下面；扁平 {@code *.md} 没有 dir，
     * 用它自己的位置反推。UI 靠这个标记告诉用户"这条技能哪来的"。
     */
    public synchronized String scopeOf(Skill skill) {
        if (skill == null || skill.name() == null) {
            return "";
        }
        return projectSkills.contains(skill.name().toLowerCase(Locale.ROOT)) ? "project" : "global";
    }

    /** 全部扫描目录，按优先级从低到高（全局在前，项目在后）。 */
    public List<Path> roots() {
        return roots;
    }

    /** 供 Main / Web / 子代理注册的三个加载工具。 */
    public List<Tool> tools() {
        return List.of(
                new SkillListTool(this),
                new SkillViewTool(this),
                new SkillReadTool(this)
        );
    }

    /** 触发词匹配，留给以后做“提示”或测试；当前主流程不自动注入。 */
    public synchronized Skill match(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        String text = input.toLowerCase(Locale.ROOT);
        for (Skill skill : skills) {
            for (String trigger : skill.triggers()) {
                if (!trigger.isBlank() && text.contains(trigger.toLowerCase(Locale.ROOT))) {
                    return skill;
                }
            }
        }
        return null;
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() > max ? text.substring(0, max) + "…" : text;
    }
}
