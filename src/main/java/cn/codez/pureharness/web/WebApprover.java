package cn.codez.pureharness.web;

import cn.codez.pureharness.core.Approver;
import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Tool;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Web 审批器。和 CLI 的 {@code CliApprover} 是同一种东西，只是问题通过网络发给浏览器。
 * <p>
 * 审批调用发生在 AgentLoop 的线程里；这里会一直阻塞，直到浏览器 POST 一个决定，
 * 或者 10 分钟超时（按拒绝处理）。这就是"人在回路"里那条看不见的等待。
 */
final class WebApprover implements Approver {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 当前 run 的 ThreadLocal。工具执行发生在 run 线程里，所以这里能拿到正确的上下文。 */
    static final ThreadLocal<RunContext> CURRENT = new ThreadLocal<>();

    @Override
    public Decision approve(Tool tool, Map<String, Object> arguments) {
        RunContext context = CURRENT.get();
        if (context == null || context.cancelled() || context.sse.closed()) {
            return Decision.DENY;
        }

        String approvalId = "ap_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        CompletableFuture<Decision> future = context.awaitApproval(approvalId);
        try {
            String argumentsJson;
            try {
                argumentsJson = MAPPER.writeValueAsString(arguments);
            } catch (Exception e) {
                argumentsJson = String.valueOf(arguments);
            }
            Risk risk = tool.risk(arguments);
            context.emit("approval.request", Map.of(
                    "runId", context.runId,
                    "approvalId", approvalId,
                    "tool", tool.name(),
                    "arguments", argumentsJson,
                    "risk", risk.name()
            ));

            Decision decision = future.get(10, TimeUnit.MINUTES);
            context.emit("approval.resolved", Map.of(
                    "approvalId", approvalId,
                    "decision", decision.name().toLowerCase(Locale.ROOT)
            ));
            return decision;
        } catch (Exception e) {
            context.emit("approval.resolved", Map.of(
                    "approvalId", approvalId,
                    "decision", "deny"
            ));
            return Decision.DENY;
        } finally {
            context.removeApproval(approvalId);
        }
    }
}
