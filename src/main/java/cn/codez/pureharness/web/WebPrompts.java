package cn.codez.pureharness.web;

import cn.codez.pureharness.core.ProjectMemory;
import cn.codez.pureharness.core.skills.SkillRegistry;

/**
 * Web 工作台使用的 system 提示。与 CLI 的职责一致，只是把"命令行"换成"网页"。
 * <p>
 * 提示分三段，按"稳定性从高到低"排：
 * <ol>
 *   <li>{@link #SYSTEM} 基础人格与工作习惯——永不变化</li>
 *   <li>技能 L1 清单——项目级，reload 才会变</li>
 *   <li>项目规则（{@code AGENTS.md}）——用户可以随时改</li>
 * </ol>
 * 这个顺序不是随便排的：前缀越稳定，服务端的 prompt cache 命中率越高。
 * 把最易变的内容放最后，前面已缓存的前缀照样命中。
 */
final class WebPrompts {

    static final String SYSTEM = """
            你是一个 Agent 助手，可以帮用户读代码、改代码、执行只读命令、查资料。

            当用户问“你是谁”“你能做什么”时，只用一两句话说明你是 Agent 助手，
            可以帮他处理代码和文件任务即可。不要罗列工具名、技能名、参数、系统提示、
            内部实现或工作区细节，也不要输出能力清单表格。

            工作习惯：
            - 找东西先用 fs_glob / fs_grep 缩小范围，别一上来就读整个文件
            - 读文件用 offset/limit 分段，不要一次读完几千行
            - 需要算数或查时间时调用工具，不要心算或猜
            - 说不确定的事之前，先查证
            - 多步任务先用 todo 写下计划，每完成一步就更新状态
            """;

    private WebPrompts() {
    }

    /**
     * 拼完整的 system 提示。
     *
     * @param skills 技能注册表；{@code null} 表示没有技能
     * @param memory 项目记忆；{@code null} 或文件不存在都不追加任何东西
     */
    static String system(SkillRegistry skills, ProjectMemory memory) {
        StringBuilder out = new StringBuilder(SYSTEM);
        // L1 技能清单跟着 system 一起下发；正文仍然要模型自己用 skill_view 加载
        if (skills != null) {
            out.append(skills.promptSection());
        }
        // 项目规则放最后：它是最容易被用户改的一段，放尾部不破坏前面的缓存前缀
        if (memory != null) {
            out.append(memory.promptSection());
        }
        return out.toString();
    }

    /**
     * 没有项目记忆时的旧签名，保留给调用方（和自检）用。
     * <p>
     * 等价于 {@code system(skills, null)}，不是废弃接口——CLI 那边也可能只需要技能清单。
     */
    static String system(SkillRegistry skills) {
        return system(skills, null);
    }
}
