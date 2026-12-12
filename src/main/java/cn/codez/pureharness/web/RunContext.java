package cn.codez.pureharness.web;

import cn.codez.pureharness.core.Approver;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一次 run 的上下文：SSE 写出口、等待中的审批、取消标记。
 * <p>
 * 审批是同步阻塞 AgentLoop 线程的：{@link WebApprover} 在这里挂一个 future，
 * HTTP 的审批接口收到用户决定后再 complete 它。
 */
final class RunContext {

    final String runId;
    final SessionRuntime runtime;
    final SseWriter sse;
    final long startedAt = System.currentTimeMillis();

    private final Map<String, CompletableFuture<Approver.Decision>> approvals = new ConcurrentHashMap<>();
    private volatile boolean cancelled;

    RunContext(String runId, SessionRuntime runtime, SseWriter sse) {
        this.runId = runId;
        this.runtime = runtime;
        this.sse = sse;
    }

    void emit(String event, Object data) {
        try {
            sse.send(event, data);
        } catch (IOException e) {
            // 客户端断开：标记取消，让 agent 在下一个检查点退出
            cancelled = true;
        }
    }

    boolean cancelled() {
        return cancelled;
    }

    void cancel() {
        cancelled = true;
        approvals.values().forEach(future -> future.complete(Approver.Decision.DENY));
        emit("run.cancelled", Map.of("runId", runId));
    }

    CompletableFuture<Approver.Decision> awaitApproval(String approvalId) {
        CompletableFuture<Approver.Decision> future = new CompletableFuture<>();
        approvals.put(approvalId, future);
        return future;
    }

    void resolveApproval(String approvalId, Approver.Decision decision) {
        CompletableFuture<Approver.Decision> future = approvals.get(approvalId);
        if (future != null) {
            future.complete(decision);
        }
    }

    void removeApproval(String approvalId) {
        approvals.remove(approvalId);
    }
}
