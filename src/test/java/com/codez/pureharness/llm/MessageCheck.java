package com.codez.pureharness.llm;

import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;

import java.util.List;

/**
 * @author Wangzzz
 * @version 1.0
 * @data 2026/12/7 23:01
 */
public final class MessageCheck {

    private MessageCheck(){}

    public static void main(String[] args) {
        System.out.println("① user");
        print(Message.user("北京今天能穿短袖吗？"));

        System.out.println();
        System.out.println("② assistant 纯文本");
        print(Message.assistant("能，26 度。"));

        System.out.println();
        System.out.println("③ assistant 要调工具（两个，验证多 tool_calls）");
        print(Message.assistantToolCalls(List.of(
                new ToolCall("call_abc123", "get_weather", "{\"city\":\"北京\"}"),
                new ToolCall("call_def456", "get_time", "{\"city\":\"北京\"}"))));


        System.out.println();
        System.out.println("④ tool 回填");
        print(Message.tool("call_abc123", "26 度，晴"));

        System.out.println();
        Message origin = Message.assistantToolCalls(List.of(
                new ToolCall("call_abc123", "get_weather", "{\"city\":\"北京\"}")));
        Message back = Message.fromWire(origin.toWire());
        System.out.println("⑤ 往返一致：" + origin.toWire().equals(back.toWire()));
    }

    private static void print(Message message) {
        System.out.println("   " + message.toWire());
    }
}
