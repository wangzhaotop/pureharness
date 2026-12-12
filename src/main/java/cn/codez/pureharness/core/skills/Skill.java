package cn.codez.pureharness.core.skills;

import java.nio.file.Path;
import java.util.List;

/**
 * 一个技能包。最小形态就是 {@code skills/<name>/SKILL.md}。
 * <p>
 * {@code body} 是 L2——只有模型调 {@code skill_view} 时才进上下文；
 * {@code dir} 用来读 L3 的 references / scripts。扁平 {@code skills/*.md}
 * 没有附件目录，{@code dir} 为 null。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public record Skill(
        String name,
        String description,
        List<String> triggers,
        String body,
        Path dir
) {
}
