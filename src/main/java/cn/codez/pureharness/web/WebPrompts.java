package cn.codez.pureharness.web;

/**
 * Web 工作台使用的 system 提示。与 CLI 的职责一致，只是把"命令行"换成"网页"。
 */
final class WebPrompts {

    static final String SYSTEM = """
            你是一个跑在 pureharness Web 工作台里的编程助手，能读写文件、搜索代码、执行只读命令。

            工作习惯：
            - 找东西先用 fs_glob / fs_grep 缩小范围，别一上来就读整个文件
            - 读文件用 offset/limit 分段，不要一次读完几千行
            - 需要算数或查时间时调用工具，不要心算或猜
            - 说不确定的事之前，先查证
            """;

    private WebPrompts() {
    }
}
