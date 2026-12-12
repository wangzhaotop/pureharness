package cn.codez.pureharness.core.skills;

import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;

import java.util.Map;

/**
 * L1 的完整版：列出所有技能。系统提示里的清单被截断时用。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class SkillListTool implements Tool {

    private final SkillRegistry registry;

    public SkillListTool(SkillRegistry registry) {
        this.registry = registry;
    }

    @Override
    public String name() {
        return "skills_list";
    }

    @Override
    public String description() {
        return "列出所有技能的名称、描述、触发词和附件数量。"
                + "系统提示里的技能清单被截断，或者你不确定该用哪个技能时调用。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object().build();
    }

    @Override
    public Risk risk(Map<String, Object> arguments) {
        return Risk.LOW;
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        if (registry.isEmpty()) {
            return "（没有加载任何技能。把技能放到工作区的 skills/ 目录即可）";
        }
        StringBuilder out = new StringBuilder("技能（" + registry.size() + "）：\n");
        for (Skill skill : registry.list()) {
            out.append("- ").append(skill.name());
            if (!skill.description().isBlank()) {
                out.append("：").append(skill.description());
            }
            if (!skill.triggers().isEmpty()) {
                out.append("\n  触发：").append(String.join("、", skill.triggers()));
            }
            int files = registry.files(skill).size();
            out.append("\n  附件：").append(files).append(" 个\n");
        }
        return out.toString().strip();
    }
}
