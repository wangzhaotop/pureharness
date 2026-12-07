package cn.codez.pureharness.llm;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模型要求调用的一个工具。
 * <p>
 * 报文形状（嵌在 assistant 消息的 tool_calls 数组里）：
 * {"id":"call_abc123","type":"function",
 * "function":{"name":"get_weather","arguments":"{\"city\":\"北京\"}"}}
 *
 * @author Wangzzz
 * @version 1.0
 * @data 2026/12/7 22:03
 */
public record ToolCall(String id , String name , String arguments) {

    /**
     * 领域 -> 报文
     */
    public Map<String, Object> toWire(){
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", name);
        function.put("arguments", arguments);   // 注意：是字符串，不是对象

        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("id", id);
        wire.put("type", "function");           // 必填，少了直接 400
        wire.put("function", function);
        return wire;
    }

    /**
     * 报文 -> 领域
     */
    public static ToolCall fromWire(Map<String,Object> wire){
        if (wire == null) {
            return null;
        }
        Map<String, Object> function = Wire.asObj(wire.get("function"));
        return new ToolCall(
                Wire.str(wire,"id"),
                Wire.str(function,"name"),
                Wire.str(function,"arguments"));
    }


}
