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

    private final List<Message> history = new ArrayList<>();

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

    /** 活引用，直接往里 add 就是改历史。 */
    public List<Message> history() {
        return history;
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
