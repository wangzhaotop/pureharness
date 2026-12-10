package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.CalculatorTool;
import cn.codez.pureharness.core.tools.GetTimeTool;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * 工具 schema 的字节稳定性验收。
 * <p>
 * 为什么这件事值得单独测：服务端 prompt cache 是**前缀精确匹配**。
 * 同样的工具定义，只要序列化出来的字节有一个字符不同，缓存就全废，
 * 每次请求都按全价计费。所以"构建一次 + 顺序稳定"是硬要求，不是优化建议。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class ToolSchemaCheck {

    private static int passed;
    private static int failed;

    private ToolSchemaCheck() {
    }

    public static void main(String[] args) {
        System.out.println("ToolSchemaCheck —— 工具定义的字节稳定性");
        System.out.println();

        ToolRegistry tools = new ToolRegistry()
                .register(new GetTimeTool())
                .register(new CalculatorTool());

        // ---------- ① 同一份 registry，多次取必须完全一致 ----------
        System.out.println("① 多次调用 schemas()");
        String first = serialize(tools.schemas());
        String second = serialize(tools.schemas());
        System.out.println("   第 1 次 " + first.length() + " 字符");
        System.out.println("   第 2 次 " + second.length() + " 字符");

        check("两次序列化字节完全一致", first.equals(second));
        check("返回同一个实例（只构建一次）", tools.schemas() == tools.schemas());

        // ---------- ② 追加工具不能动到前面的前缀 ----------
        System.out.println();
        System.out.println("② 追加工具时的前缀稳定性");
        ToolRegistry growing = new ToolRegistry().register(new GetTimeTool());
        String before = serialize(growing.schemas());

        growing.register(new CalculatorTool());
        String after = serialize(growing.schemas());

        System.out.println("   追加前 " + before.length() + " 字符");
        System.out.println("   追加后 " + after.length() + " 字符");

        // before 是 "[{get_time}]"，去掉结尾的 ] 就是纯前缀
        String prefix = before.substring(0, before.length() - 1);
        check("追加后原前缀一个字节都没变", after.startsWith(prefix));
        check("新工具确实加进来了", after.contains("calculator"));

        // ---------- ③ 顺序由注册顺序决定，不是 hash ----------
        System.out.println();
        System.out.println("③ 工具顺序 = 注册顺序");
        check("get_time 在 calculator 前面",
                after.indexOf("get_time") < after.indexOf("calculator"));

        // ---------- ④ 重新注册同名工具会顶掉旧的，缓存失效 ----------
        System.out.println();
        System.out.println("④ 重新注册触发重建");
        List<Map<String, Object>> snapshot = tools.schemas();
        tools.register(new GetTimeTool());
        check("register 之后返回新实例", tools.schemas() != snapshot);
        check("内容仍然一致（同名同实现）", serialize(tools.schemas()).equals(first));

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static String serialize(List<Map<String, Object>> schemas) {
        try {
            return new ObjectMapper().writeValueAsString(schemas);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void check(String label, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  ✓ " + label);
        } else {
            failed++;
            System.out.println("  ✗ " + label);
        }
    }
}
