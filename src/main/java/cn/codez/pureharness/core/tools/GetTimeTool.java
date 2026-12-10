package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * 查当前时间。最简的工具——一个参数、一行实现。
 * <p>
 * 它存在的意义不是"查时间"，而是证明：<b>模型不会算时间，但它会调工具。</b>
 * 你问"现在几点"，模型不会瞎编，它会调这个。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class GetTimeTool implements Tool {

    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss EEEE");

    @Override
    public String name() {
        return "get_time";
    }

    @Override
    public String description() {
        return "查询当前的日期和时间。用户问\"现在几点\"\"今天几号\"\"今天星期几\"时使用。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("timezone", "IANA 时区名，例如 Asia/Shanghai、America/New_York。留空用本机时区", false)
                .build();
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        Object raw = arguments.get("timezone");
        String timezone = raw instanceof String s ? s.strip() : "";

        ZoneId zone = timezone.isEmpty() ? ZoneId.systemDefault() : ZoneId.of(timezone);
        return ZonedDateTime.now(zone).format(FORMAT) + " (" + zone + ")";
    }
}
