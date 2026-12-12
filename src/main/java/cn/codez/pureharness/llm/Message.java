package cn.codez.pureharness.llm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一条对话消息
 * 整个 OpenAI 协议里，消息只有四种形状，没有第五种：
 * system    设定人格 / 规则
 * user      用户说的话
 * assistant 模型说的话（可以附带 tool_calls）
 * tool      工具执行结果（靠 tool_call_id 关联回 assistant 的那次请求）
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-07
 */
public record Message(String role, String content, List<ToolCall> toolCalls, String toolCallId,
                      Usage usage) {

    /**
     * 四参构造：不带用量的消息。
     * <p>
     * 绝大多数消息都用这个——用量只有 assistant 那一条需要记。
     */
    public Message(String role, String content, List<ToolCall> toolCalls, String toolCallId) {
        this(role, content, toolCalls, toolCallId, null);
    }

    /**
     * 挂上本次调用的用量，返回新消息。
     * <p>
     * <b>usage 是观测字段，不上协议。</b>{@link #toWire()} 不会写它——
     * 协议里没有这个位置，模型也不需要知道花了多少钱。
     * 它只用于两件事：界面上显示"这次花了多少"，以及存盘后重新打开还能看到。
     */
    public Message withUsage(Usage usage) {
        return new Message(role, content, toolCalls, toolCallId, usage);
    }

    public static final String SYSTEM = "system";
    public static final String USER = "user";
    public static final String ASSISTANT = "assistant";
    public static final String TOOL = "tool";

    /**
     * 紧凑构造器：把 null 归一化，免得后面到处判空。
     */
    public Message {
        content = content == null ? "" : content;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    //四种方法的工厂消息
    public static Message system(String content) {
        return new Message(SYSTEM, content, null, null);
    }

    public static Message user(String content) {
        return new Message(USER, content, null, null);
    }

    public static Message assistant(String content) {
        return new Message(ASSISTANT, content, null, null);
    }

    /**
     * 模型说"请帮我执行这些工具"。content 留空串，不能省。
     */
    public static Message assistantToolCalls(List<ToolCall> calls) {
        return new Message(ASSISTANT, "", calls, null);
    }

    /**
     * 工具执行完，把结果回填给模型。toolCallId 必须和请求时的一一对上。
     */
    public static Message tool(String toolCallId, String content) {
        return new Message(TOOL, content, null, toolCallId);
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }

    // 领域对象 -> 报文
    public Map<String, Object> toWire() {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("role", role);

        if (ASSISTANT.equals(role) && hasToolCalls()) {
            // 坑 1：content 必须存在（写空串），部分网关缺这个字段直接 400
            wire.put("content", content);
            List<Object> calls = new ArrayList<>();
            for (ToolCall call : toolCalls) {
                calls.add(call.toWire());
            }
            wire.put("tool_calls", calls);
            return wire;
        }

        if (TOOL.equals(role)) {
            // 坑 2：tool 消息靠 tool_call_id 关联，不是靠文本
            wire.put("tool_call_id", toolCallId);
            wire.put("content", content);
            return wire;
        }

        wire.put("content", content);
        return wire;
    }

    // 报文  -> 领域对象
    public static Message fromWire(Map<String, Object> wire) {
        if (wire == null) {
            return null;
        }
        List<ToolCall> calls = null;
        List<Object> rawCalls = Wire.asList(wire.get("tool_calls"));

        if (rawCalls != null) {
            calls = new ArrayList<>();
            for (Object raw : rawCalls) {
                ToolCall call = ToolCall.fromWire(Wire.asObj(raw));
                if (call != null) {
                    calls.add(call);
                }
            }
        }
        return new Message(
                Wire.str(wire,"role"),
                Wire.str(wire,"content"),
                calls,
                Wire.str(wire,"tool_call_id")
        );

    }


}
