package cn.codez.pureharness.mcp;

import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Tool;

import java.util.Map;

/**
 * MCP 的资源 / 提示词不是“工具”，但模型只会调工具。
 * <p>
 * 所以每个 server 额外挂四个元工具，把 resources / prompts 也变成模型能触达的能力：
 * <ul>
 *   <li>{@code mcp__<server>__list_resources} / {@code read_resource}</li>
 *   <li>{@code mcp__<server>__list_prompts} / {@code get_prompt}</li>
 * </ul>
 * 这样不用给模型加新协议，ToolRegistry 仍然是唯一的入口。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class McpMetaTool implements Tool {

    @FunctionalInterface
    public interface Action {
        String run(Map<String, Object> arguments) throws Exception;
    }

    private final String name;
    private final String description;
    private final Map<String, Object> parameters;
    private final Risk risk;
    private final Action action;

    public McpMetaTool(String name, String description, Map<String, Object> parameters,
                       Risk risk, Action action) {
        this.name = name;
        this.description = description;
        this.parameters = parameters;
        this.risk = risk;
        this.action = action;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String description() {
        return description;
    }

    @Override
    public Map<String, Object> parameters() {
        return parameters;
    }

    @Override
    public Risk risk(Map<String, Object> arguments) {
        return risk == null ? Risk.LOW : risk;
    }

    @Override
    public String execute(Map<String, Object> arguments) throws Exception {
        return action.run(arguments);
    }
}
