package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Session;
import cn.codez.pureharness.core.TodoItem;
import cn.codez.pureharness.core.Tool;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 计划清单工具：模型用它把"要做哪几步"写下来，并在每步前后改状态。
 * <p>
 * <b>为什么一个工具既是读又是写</b>：模型维护计划的动作只有两种——
 * "我打算这么做"（覆盖写整份清单）和"我现在做到哪了"（读一眼）。
 * 拆成两个工具（{@code todo_set} / {@code todo_get}）会让工具表更长、
 * 模型更容易选错。用一个工具、靠参数有无区分，行为更可预测：
 * <pre>
 * 传 items  → 替换清单，返回格式化后的清单
 * 不传 items → 只读，返回当前清单
 * </pre>
 * <b>为什么是整份替换而不是增删改</b>：整份替换是幂等的。模型每次都能看到
 * 完整清单，然后重新写一遍——不会出现"删了不该删的那条"这种不可逆操作。
 * 清单只有几行，重写一遍的成本远低于状态搞乱的代价。
 * <p>
 * <b>risk 是 LOW</b>：它只改会话里的一个内存字段，不碰文件、不跑命令。
 * 让用户为"更新计划"点一次批准，会让整个计划功能变得没人用。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
public final class TodoTool implements Tool {

    /** 一次最多写这么多条，防止模型把整份需求文档切成几百条塞进来。 */
    private static final int MAX_ITEMS = 50;

    /** 单条正文长度上限。 */
    private static final int MAX_TEXT = 200;

    private final Session session;

    /**
     * @param session 会话；清单存在它身上，所以工具必须绑到一个具体会话
     */
    public TodoTool(Session session) {
        if (session == null) {
            throw new IllegalArgumentException("session 不能为空");
        }
        this.session = session;
    }

    @Override
    public String name() {
        return "todo";
    }

    @Override
    public String description() {
        return "维护当前会话的计划清单（待办列表）。"
                + "开始一个多步任务前，先把步骤写进 items（每条 {id,text,status}），"
                + "之后每完成一步就用 items 重新提交整份清单并更新 status。"
                + "不传 items 时只读，返回当前清单。"
                + "status 取值：pending（待办）、in_progress（进行中）、done（已完成）。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .raw("items", Map.of(
                        "type", "array",
                        "description", "完整的新清单。传了就整体替换旧清单；不传则只读当前清单",
                        "items", Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "id", Map.of(
                                                "type", "string",
                                                "description", "条目 id，例如 1、2、3，用于引用"
                                        ),
                                        "text", Map.of(
                                                "type", "string",
                                                "description", "这一步要做什么，一句话说清"
                                        ),
                                        "status", Map.of(
                                                "type", "string",
                                                "enum", List.of("pending", "in_progress", "done"),
                                                "description", "状态，默认 pending"
                                        )
                                ),
                                "required", List.of("text")
                        )
                ), false)
                .build();
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        Object raw = arguments == null ? null : arguments.get("items");
        if (raw == null) {
            // 只读模式：模型想确认"现在清单长什么样"
            return format(current());
        }

        List<TodoItem> parsed = parse(raw);
        if (parsed.isEmpty()) {
            // 传了 items 但是空的：这是"清空计划"的合法表达，不是错误。
            // 一个任务做完之后模型会这么调，会话里就不该再挂着旧清单。
            session.setTodos(List.of());
            return "计划已清空。";
        }
        session.setTodos(parsed);
        return format(current());
    }

    /** 当前清单快照。拷贝一份再返回，避免调用方遍历时工具正在改。 */
    private List<TodoItem> current() {
        return List.copyOf(session.todos());
    }

    /**
     * 解析模型给的 items。
     * <p>
     * 三种写法都接受：对象数组（标准）、字符串数组（模型偷懒）、单个对象。
     * 认不出来的条目直接跳过——宁可少一条待办，也不要让整次调用失败。
     */
    private static List<TodoItem> parse(Object raw) {
        List<TodoItem> items = new ArrayList<>();
        if (raw instanceof Map<?, ?> single) {
            addItem(items, single);
            return items;
        }
        if (!(raw instanceof List<?> list)) {
            return items;
        }
        int index = 0;
        for (Object entry : list) {
            if (items.size() >= MAX_ITEMS) {
                System.err.println("[todo] 条目超过 " + MAX_ITEMS + " 条，多余的丢弃");
                break;
            }
            index++;
            if (entry instanceof Map<?, ?> map) {
                addItem(items, map);
            } else if (entry instanceof String text && !text.isBlank()) {
                items.add(new TodoItem(String.valueOf(index), clip(text)));
            }
        }
        return items;
    }

    private static void addItem(List<TodoItem> items, Map<?, ?> map) {
        Object rawText = map.get("text");
        String text = rawText == null ? "" : String.valueOf(rawText).strip();
        if (text.isEmpty()) {
            return;   // 没有正文的条目没有意义
        }
        Object rawId = map.get("id");
        String id = rawId == null ? "" : String.valueOf(rawId).strip();
        if (id.isEmpty()) {
            id = String.valueOf(items.size() + 1);
        }
        items.add(new TodoItem(id, clip(text), TodoItem.Status.parse(map.get("status"))));
    }

    private static String clip(String text) {
        String stripped = text.strip();
        return stripped.length() > MAX_TEXT ? stripped.substring(0, MAX_TEXT) + "…" : stripped;
    }

    /**
     * 格式化成模型好读的清单。
     * <p>
     * 用 {@code [ ]} / {@code [~]} / {@code [x]} 这种方框标记，是因为模型
     * 在训练数据里见过太多这种清单，能立刻抓住"哪几条做完了"。
     * 最后附一行进度统计，让模型知道还剩多少——它据此决定要不要继续。
     */
    private static String format(List<TodoItem> items) {
        if (items.isEmpty()) {
            return "当前没有计划。需要多步任务时，用 todo 传 items 写下步骤。";
        }
        StringBuilder out = new StringBuilder("计划清单（" + items.size() + " 条）：\n");
        int done = 0;
        for (TodoItem item : items) {
            out.append('-').append(box(item.status())).append(' ')
                    .append(item.id()).append(". ").append(item.text())
                    .append("（").append(item.status().label()).append("）\n");
            if (item.done()) {
                done++;
            }
        }
        out.append("进度：").append(done).append('/').append(items.size()).append(" 已完成");
        if (done < items.size()) {
            out.append("，还剩 ").append(items.size() - done).append(" 条");
        } else {
            out.append("，全部完成");
        }
        return out.toString();
    }

    private static String box(TodoItem.Status status) {
        return switch (status) {
            case DONE -> "[x]";
            case IN_PROGRESS -> "[~]";
            case PENDING -> "[ ]";
        };
    }
}
