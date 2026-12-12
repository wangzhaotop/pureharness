package cn.codez.pureharness.core.skills;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;

import java.util.Map;

/**
 * L3 加载器：按需读技能目录里的 references / scripts。
 * <p>
 * 路径被锁在技能目录内，读不到 {@code ../../.ssh/id_rsa}。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class SkillReadTool implements Tool {

    private final SkillRegistry registry;

    public SkillReadTool(SkillRegistry registry) {
        this.registry = registry;
    }

    @Override
    public String name() {
        return "skill_read";
    }

    @Override
    public String description() {
        return "读取技能目录里的附件（references / scripts 等）。"
                + "只能读 skill_view 返回的附件清单里的路径，不能越出技能目录。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("name", "技能名", true)
                .string("path", "附件相对路径，例如 references/checklist.md", true)
                .build();
    }

    @Override
    public Risk risk(Map<String, Object> arguments) {
        return Risk.LOW;
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        return registry.readFile(
                Args.require(arguments, "name"),
                Args.require(arguments, "path"));
    }
}
