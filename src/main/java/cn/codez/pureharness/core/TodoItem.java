package cn.codez.pureharness.core;

import java.util.Locale;

/**
 * 计划里的一条待办。
 * <p>
 * <b>为什么要它</b>：模型处理"先改 A、再改 B、最后跑测试"这种多步任务时，
 * 一旦上下文被压缩或者轮次跑多了，很容易忘记自己做到哪一步、还剩哪几步。
 * 把这些步骤放到一个**结构化的、每轮都能看到的清单**里，比让它自己回忆历史可靠得多。
 * 这就是 Claude Code 的 todo 列表、Cursor 的 plan 面板在做的事。
 * <p>
 * <b>为什么是 record</b>：一条待办就是三个不可变字段，没有行为。
 * 状态变化用 {@link #withStatus} 产生新对象，避免"改了一半"的中间态——
 * 清单会被写盘、被 API 读、被模型改，不可变对象让这三条路互不干扰。
 * <p>
 * <b>为什么状态是三个而不是更多</b>：{@code pending → in_progress → done} 是
 * 模型能可靠区分的粒度。加 {@code blocked} / {@code cancelled} 这类状态，
 * 模型会乱用，最后清单比不用还乱。真做不了的事，模型会自己说。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
public record TodoItem(String id, String text, Status status) {

    /** 待办状态。{@code wireName} 是落盘和 API 用的字面量。 */
    public enum Status {
        PENDING("pending", "待办"),
        IN_PROGRESS("in_progress", "进行中"),
        DONE("done", "已完成");

        private final String wireName;
        private final String label;

        Status(String wireName, String label) {
            this.wireName = wireName;
            this.label = label;
        }

        /** 落盘 / API 用的名字，例如 {@code in_progress}。 */
        public String wireName() {
            return wireName;
        }

        /** 给人看的中文标签。 */
        public String label() {
            return label;
        }

        /**
         * 宽松解析：接受 {@code in_progress} / {@code in-progress} / {@code doing} /
         * {@code 进行中} 等写法，认不出来就当 {@link #PENDING}。
         * <p>
         * 为什么不报错：状态是模型填的，它经常写成 {@code in-progress} 或者大写。
         * 为这点小错让整次 todo 调用失败，代价远大于"退化成待办"。
         */
        public static Status parse(Object raw) {
            if (raw == null) {
                return PENDING;
            }
            String text = String.valueOf(raw).strip().toLowerCase(Locale.ROOT)
                    .replace('-', '_').replace(' ', '_');
            return switch (text) {
                case "in_progress", "inprogress", "doing", "active", "current", "进行中", "在做" ->
                        IN_PROGRESS;
                case "done", "completed", "complete", "finished", "ok", "已完成", "完成" -> DONE;
                default -> PENDING;
            };
        }
    }

    /**
     * 紧凑构造器：把 null 归一化，并给空 id 兜一个默认值。
     * <p>
     * id 是清单里的定位键（模型靠它说"把第几条改成完成"），不能为空。
     * 模型偶尔会漏填，这里按序号补一个——总比让整条待办被丢掉强。
     */
    public TodoItem {
        text = text == null ? "" : text.strip();
        status = status == null ? Status.PENDING : status;
        if (id == null || id.isBlank()) {
            id = String.valueOf(Math.abs(text.hashCode()));
        } else {
            id = id.strip();
        }
    }

    /** 三参便捷构造：不给状态就是待办。 */
    public TodoItem(String id, String text) {
        this(id, text, Status.PENDING);
    }

    /** 换状态，返回新对象。 */
    public TodoItem withStatus(Status next) {
        return new TodoItem(id, text, next);
    }

    public boolean done() {
        return Status.DONE == status;
    }
}
