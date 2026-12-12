package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.Message;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 一个会话 = 一个 id + 一段历史。
 * <p>
 * id 就是文件名（不带扩展名），形如 {@code 20261211-213045}。
 * 用时间戳当 id 而不是 UUID，是因为人要能一眼看出"这是哪天几点聊的"，
 * 而且天然可排序——{@code /sessions} 不用额外查时间就能排出先后。
 * <p>
 * <b>history 是活引用</b>：AgentLoop 每轮往里加消息，存盘时读的就是这个 list。
 * 所以这里刻意不做 {@code List.copyOf}——会话本来就是会变的东西。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class Session {

    /** id 格式：精确到秒。再细人就看不懂了，粗到分又会撞车。 */
    private static final DateTimeFormatter ID_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** 展示用格式。 */
    private static final DateTimeFormatter DISPLAY_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final String id;
    private final long createdAt;

    /**
     * 最后一次落盘的时间。
     * <p>
     * 单独一个字段而不是复用 createdAt：会话是可以一直聊下去的，
     * "创建时间"和"最后一次说话"能差好几天，{@code /sessions} 要按后者排。
     */
    private long updatedAt;

    /**
     * 用户起的名字；{@code null} 表示没命名。
     * <p>
     * 没命名时 {@code /sessions} 不显示空白，而是回落到"取第一条 user 消息前 32 字"的
     * 自动摘要——所以这里允许为 null，而不是塞个默认串。
     */
    private String title;

    /** 是否置顶。置顶的会话在列表里排最前，跟 updatedAt 无关。 */
    private boolean pinned;

    /**
     * 所属项目 id；{@code null} 表示"不属于任何项目"的通用对话。
     * <p>
     * 老文件里没有这个字段，读回来一律算 {@link Project#DEFAULT_ID}——
     * 升级前所有会话都属于"启动目录"那一个项目，正好对上。
     * <p>
     * <b>null 是合法的</b>：侧边栏把会话分成"项目里的"和"对话区"两摞，
     * 后者就是没有项目的会话。它们不会出现在任何 {@code store.list(projectId)} 里，
     * 只由 {@link SessionStore#listAll()} 统一捞出来。
     */
    private String projectId = Project.DEFAULT_ID;

    private final List<Message> history = new ArrayList<>();

    /**
     * 计划清单，模型用 {@code todo} 工具维护。
     * <p>
     * <b>和 history 一样是活引用</b>：{@code TodoTool} 直接替换这个 list 的内容，
     * 存盘时读的就是它。做成不可变副本的话，工具改了清单、存盘却还是旧的。
     * <p>
     * 老会话文件里没有这个字段，读回来就是空表——没有计划本来也是合法状态。
     */
    private final List<TodoItem> todos = new ArrayList<>();

    public Session(String id, long createdAt) {
        this(id, createdAt, List.of());
    }

    public Session(String id, long createdAt, List<Message> history) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("会话 id 不能为空");
        }
        this.id = id;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
        if (history != null) {
            this.history.addAll(history);
        }
    }

    /** 造一个新会话（只在内存里，还没落盘）。 */
    public static Session create() {
        long now = System.currentTimeMillis();
        return new Session(nowId(), now);
    }

    /** 当前时刻对应的会话 id，形如 {@code 20261211-213045}。 */
    public static String nowId() {
        return LocalDateTime.now().format(ID_FORMAT);
    }

    public String id() {
        return id;
    }

    public long createdAt() {
        return createdAt;
    }

    public long updatedAt() {
        return updatedAt;
    }

    /** 用户起的名字；没命名返回 {@code null}。 */
    public String title() {
        return title;
    }

    /**
     * 设置标题。前后空白会被 trim，空串归一化成 {@code null}（等同"未命名"）。
     */
    public void setTitle(String title) {
        if (title == null) {
            this.title = null;
            return;
        }
        String trimmed = title.strip();
        this.title = trimmed.isEmpty() ? null : trimmed;
    }

    public boolean pinned() {
        return pinned;
    }

    public void setPinned(boolean pinned) {
        this.pinned = pinned;
    }

    /**
     * 所属项目 id；{@code null} 表示这是一条"通用对话"，不属于任何项目。
     * <p>
     * 老会话永远是具体值（{@link Project#DEFAULT_ID}），只有显式创建的无项目会话才是 null。
     */
    public String projectId() {
        return projectId;
    }

    /**
     * 设置所属项目。
     * <p>
     * 传 null / 空白 → {@code null}，即"不属于任何项目"，会话落到侧边栏的"对话"区。
     * 这是 Codex 式项目空间的核心：用户随手聊两句时不该被强迫先挑一个项目。
     * <p>
     * <b>注意和"字段缺失"的区别</b>：磁盘上没写 {@code projectId} 的老文件是"默认项目"，
     * 而写进去的空串是"无项目"。两者的判定在 {@link SessionStore} 里分开处理。
     */
    public void setProjectId(String projectId) {
        if (projectId == null || projectId.isBlank()) {
            this.projectId = null;
            return;
        }
        this.projectId = projectId.strip();
    }

    /** 活引用，直接往里 add 就是改历史。 */
    public List<Message> history() {
        return history;
    }

    /**
     * 计划清单，活引用。
     * <p>
     * 读的时候别假设线程安全：{@code TodoTool} 在一个 run 里改它，
     * Web 端可能在另一个线程读 {@code /api/sessions/{id}/todos}。
     * 调用方自己拷贝一份再遍历（{@code List.copyOf}）。
     */
    public List<TodoItem> todos() {
        return todos;
    }

    /**
     * 整体替换计划清单。
     * <p>
     * 用 {@code clear()+addAll} 而不是换 list 对象：{@link #todos()} 已经把引用
     * 交出去了（{@code TodoTool} 拿着它），换对象会让工具里的引用变成孤儿。
     */
    public void setTodos(List<TodoItem> next) {
        todos.clear();
        if (next != null) {
            for (TodoItem item : next) {
                if (item != null && !item.text().isBlank()) {
                    todos.add(item);
                }
            }
        }
    }

    /** 标记"刚动过"。存盘和加载时都要更新，否则 {@code /sessions} 的排序会错。 */
    public void touch(long millis) {
        this.updatedAt = millis;
    }

    /** 把毫秒时间戳格式化成本地时间，给 CLI 用。 */
    public static String formatTime(long millis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())
                .format(DISPLAY_FORMAT);
    }
}
