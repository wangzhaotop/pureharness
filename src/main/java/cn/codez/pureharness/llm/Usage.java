package cn.codez.pureharness.llm;

import java.util.Map;

/**
 * 一次调用的 token 用量。
 * <p>
 * 报文形状（响应顶层的 usage 字段）：
 * {"prompt_tokens":182,"completion_tokens":24,"total_tokens":206}
 * <p>
 * 为什么要在意这三个数：上下文窗口是有限资源。每轮循环都把整段 history 重新发一遍，
 * prompt_tokens 会线性增长——这就是"上下文工程"要压缩历史的原因。
 *
 * @author Wangzzz
 * @version 1.0
 * @data 2026/12/8 22:46
 */
public record Usage(long promptTokens, long completionTokens, long totalTokens) {

    public static final Usage ZERO = new Usage(0, 0, 0);

    public static Usage fromWire(Map<String , Object> wire){
        if (wire==null){
            return ZERO;
        }

        return new Usage(
                Wire.num(wire,"prompt_tokens",0),
                Wire.num(wire,"completion_tokens",0),
                Wire.num(wire,"total_tokens",0)
        );
    }
}
