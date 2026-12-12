package cn.codez.pureharness.core.skills;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;

import java.util.List;
import java.util.Map;

/**
 * L2 加载器：把一个技能的 SKILL.md 正文作为 tool result 回填给模型。
 * <p>
 * 它不“执行技能”。技能正文是指令，模型读完继续调别的工具。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class SkillViewTool implements Tool {

    private final SkillRegistry registry;

    public SkillViewTool(SkillRegistry registry) {
        this.registry = registry;
    }

    @Override
    public String name() {
        return "skill_view";
    }

    @Override
    public String description() {
        return "加载一个技能的完整说明（SKILL.md 正文）。先看系统提示里的技能清单，"
                + "判断相关后再调用；不要凭技能名猜内容。返回正文和可用附件清单。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("name", "技能名，从系统提示的技能清单里选", true)
                .build();
    }

    @Override
    public Risk risk(Map<String, Object> arguments) {
        return Risk.LOW;
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        Skill skill = registry.require(Args.require(arguments, "name"));
        StringBuilder out = new StringBuilder();
        out.append("技能：").append(skill.name()).append('\n');
        if (!skill.description().isBlank()) {
            out.append("描述：").append(skill.description()).append('\n');
        }
        if (!skill.triggers().isEmpty()) {
            out.append("触发：").append(String.join("、", skill.triggers())).append('\n');
        }
        out.append("\n").append(skill.body().isBlank() ? "（这个技能没有正文）" : skill.body());

        List<String> files = registry.files(skill);
        out.append("\n\n");
        if (files.isEmpty()) {
            out.append("（没有附件）");
        } else {
            out.append("可用附件（需要时用 skill_read 读取）：\n");
            for (String file : files) {
                out.append("- ").append(file).append('\n');
            }
        }
        return out.toString().strip();
    }
}
