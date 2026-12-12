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
public record Usage(long promptTokens, long completionTokens, long totalTokens, long cachedTokens) {

    public static final Usage ZERO = new Usage(0, 0, 0, 0);

    /** 老调用点兼容：不关心缓存命中时用三参构造。 */
    public Usage(long promptTokens, long completionTokens, long totalTokens) {
        this(promptTokens, completionTokens, totalTokens, 0);
    }

    /** 缓存命中率。网关没上报 cached_tokens 时返回 0。 */
    public double cacheHitRate() {
        return promptTokens <= 0 ? 0 : Math.min(1.0, (double) cachedTokens / promptTokens);
    }

    /**
     * 累加。一次 agent run 会调好几轮模型，总用量是各轮之和。
     * <p>
     * 注意 {@code total_tokens} 也一起加，不要用 prompt+completion 重算——
     * 有些网关的 total 还包含缓存读写之类的额外计数，重算会丢。
     */
    public Usage plus(Usage other) {
        if (other == null) {
            return this;
        }
        return new Usage(
                promptTokens + other.promptTokens,
                completionTokens + other.completionTokens,
                totalTokens + other.totalTokens,
                cachedTokens + other.cachedTokens);
    }

    /** 有没有真实数据。全 0 说明网关没返回 usage（Mock 模式或某些本地网关）。 */
    public boolean isPresent() {
        return totalTokens > 0;
    }

    public static Usage fromWire(Map<String , Object> wire){
        if (wire==null){
            return ZERO;
        }

        long prompt = Wire.num(wire, "prompt_tokens", 0);
        long completion = Wire.num(wire, "completion_tokens", 0);
        long total = Wire.num(wire, "total_tokens", 0);

        // 不同厂商的缓存字段不一样，按常见变体依次尝试：
        // OpenAI: prompt_tokens_details.cached_tokens
        // DeepSeek: prompt_cache_hit_tokens
        // Anthropic 风格: cache_read_input_tokens
        long cached = 0;
        Map<String, Object> details = Wire.asObj(wire.get("prompt_tokens_details"));
        if (details != null) {
            cached = Wire.num(details, "cached_tokens", 0);
        }
        if (cached == 0) {
            cached = Wire.num(wire, "cached_tokens", 0);
        }
        if (cached == 0) {
            cached = Wire.num(wire, "prompt_cache_hit_tokens", 0);
        }
        if (cached == 0) {
            cached = Wire.num(wire, "cache_read_input_tokens", 0);
        }
        return new Usage(prompt, completion, total, cached);
    }
}
