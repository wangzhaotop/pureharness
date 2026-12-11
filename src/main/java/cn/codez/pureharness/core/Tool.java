package cn.codez.pureharness.core;

import java.util.Map;

/**
 * 一个工具。
 * <p>
 * 这是模型和真实世界之间唯一的接口。模型看不到你的代码，它只能看到
 * {@link #name()} / {@link #description()} / {@link #parameters()} 这三样东西，
 * 然后决定"要不要调、传什么参数"。
 * <p>
 * <b>description 写得好不好，直接决定工具能不能被正确调用。</b>
 * 写"查询天气"和写"查询指定城市的实时天气，返回温度和天气状况"，模型的表现天差地别。
 * <p>
 * {@link #execute} 故意声明 {@code throws Exception}——工具会读文件、发 HTTP、跑命令，
 * 什么错都可能出。但注册表会把它兜住，转成一段文字回填给模型（见 {@link ToolRegistry#execute}）。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public interface Tool {

    /** 工具名。模型用它来指定调哪个工具，建议全小写下划线。 */
    String name();

    /** 用途说明。模型靠这句话判断什么时候该用你。 */
    String description();

    /** 参数的 JSON Schema。用 {@link Schema} 构造。 */
    Map<String, Object> parameters();

    /**
     * 风险等级。审批档位据此决定要不要打扰用户。
     * <p>
     * 默认 {@link Risk#LOW}——只读操作（读文件、查时间、算数）问一次就烦一次，没人受得了。
     * <p>
     * <b>有副作用的一定要往高处标</b>。判断标准很简单：
     * "这个操作做错了，用户会损失什么吗？"
     * <p>
     * 注意参数也是风险的一部分——同一个 {@code run_command}，跑 {@code ls} 和跑
     * {@code find / -name '*.log'} 完全不是一个量级。所以这里把参数也传进来了。
     */
    default Risk risk(Map<String, Object> arguments) {
        return Risk.LOW;
    }

    /**
     * 执行。返回值会作为 {@code role: "tool"} 消息的 content 回填给模型。
     *
     * @param arguments 模型给的参数，已经解析成 Map
     */
    String execute(Map<String, Object> arguments) throws Exception;
}
