package cn.codez.pureharness.core;

/**
 * 审批档位。对应 Codex 那个下拉菜单里的三个选项。
 * <p>
 * <b>三档解决的是"信任程度"问题</b>：你刚上手时不放心，用 {@link #CONFIRM_CHANGES}；
 * 用熟了觉得写文件还是得看着，但读命令别烦我，切 {@link #AUTO}；
 * 跑批量任务不想被打断，才用 {@link #FULL_ACCESS}。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public enum ApprovalMode {

    /** 变更前确认：所有非只读操作都问。默认档。 */
    CONFIRM_CHANGES("变更前确认"),

    /** 自主模式：只在有风险时问（阻止 {@link Risk#HIGH} 那类）。 */
    AUTO("自主模式"),

    /** 完全访问：不问。危险，只在你完全信任时用。 */
    FULL_ACCESS("完全访问");

    private final String label;

    ApprovalMode(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** 这个操作在当前档位下要不要问。 */
    public boolean shouldAsk(Risk risk) {
        return switch (this) {
            case CONFIRM_CHANGES -> risk != Risk.LOW;
            case AUTO -> risk == Risk.HIGH;
            case FULL_ACCESS -> false;
        };
    }
}