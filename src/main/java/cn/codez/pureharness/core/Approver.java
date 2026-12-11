package cn.codez.pureharness.core;

import java.util.Map;

/**
 * 人工审批。危险工具执行前，给用户一次点头的机会。
 * <p>
 * <b>为什么需要它</b>：模型会读你的文件、改你的代码、跑命令。它判断错一次，
 * 你的工作就没了。审批是最后一道闸——不是不信任模型，是它没有"后果"的概念。
 * <p>
 * <b>三种回答</b>：
 * <ul>
 *   <li>{@link Decision#ALLOW} —— 批准这一次</li>
 *   <li>{@link Decision#DENY} —— 拒绝这一次</li>
 *   <li>{@link Decision#ALWAYS} —— 本次会话都批准这个工具，别再问了</li>
 * </ul>
 * <p>
 * <b>拒绝之后怎么办</b>：不是抛异常，是返回一段文字回填给模型。它会看到
 * "用户拒绝了，别重试"——然后换个思路，或者老实告诉你它需要什么权限。
 * <b>拒绝也是一种环境反馈。</b>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
@FunctionalInterface
public interface Approver {

    /** 审批结果。 */
    enum Decision {
        /** 批准这一次。 */
        ALLOW,
        /** 拒绝这一次。 */
        DENY,
        /** 本次会话都批准这个工具，之后不再问。 */
        ALWAYS
    }

    /**
     * 问用户要不要执行。
     *
     * @param tool      要执行的工具
     * @param arguments 模型给的参数（已经解析好，方便展示）
     */
    Decision approve(Tool tool, Map<String, Object> arguments);
}
