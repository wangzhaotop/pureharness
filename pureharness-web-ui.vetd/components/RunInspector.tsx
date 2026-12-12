import { approvalEvents, runEvents, type RunEvent } from "./data";

const kindIcon: Record<RunEvent["kind"], string> = {
	round: "icon-[lucide--refresh-cw]",
	tool: "icon-[lucide--terminal]",
	answer: "icon-[lucide--corner-down-left]",
	approval: "icon-[lucide--shield-alert]",
};

function EventRow({ event }: { event: RunEvent }) {
	const tone =
		event.state === "live"
			? "text-primary"
			: event.state === "wait"
				? "text-primary"
				: event.kind === "answer"
					? "text-success"
					: "text-muted";
	return (
		<div className="flex items-start gap-2.5 py-1.5">
			<span className={`${kindIcon[event.kind]} mt-0.5 size-3.5 shrink-0 ${tone}`} />
			<div className="min-w-0">
				<div className="flex items-baseline gap-2">
					<span className="font-mono text-[11px] tabular-nums text-faint">{event.time}</span>
					{event.state === "live" ? <span className="size-1.5 animate-breathe rounded-full bg-primary" /> : null}
				</div>
				<div className={`mt-0.5 text-[11.5px] leading-4 ${event.state === "live" || event.state === "wait" ? "text-surface-foreground" : "text-muted"}`}>
					{event.text}
				</div>
			</div>
		</div>
	);
}

export function RunInspector({ mode = "running" }: { mode?: "running" | "approval" | "idle" }) {
	const events = mode === "approval" ? approvalEvents : runEvents;
	const isApproval = mode === "approval";
	if (mode === "idle") {
		return (
			<aside className="flex w-[300px] shrink-0 flex-col border-l border-line bg-panel/50">
				<div className="flex h-16 items-center justify-between border-b border-line px-4">
					<div className="flex items-center gap-2">
						<span className="size-1.5 rounded-full bg-faint" />
						<span className="text-[13px] text-surface-foreground">运行记录</span>
					</div>
					<button className="flex size-7 items-center justify-center rounded-[6px] text-muted hover:bg-raised">
						<span className="icon-[lucide--panel-right-close] size-4" />
					</button>
				</div>
				<div className="flex min-h-0 flex-1 flex-col items-center justify-center px-6 text-center">
					<span className="icon-[lucide--activity] size-5 text-faint" />
					<div className="mt-3 text-[12px] text-muted">还没有运行记录</div>
					<div className="mt-1 text-[11px] leading-4 text-faint">
						发送第一条任务后，轮次、工具调用和 token 估算会实时出现在这里。
					</div>
				</div>
				<div className="border-t border-line px-4 py-3 text-[11px] leading-4 text-faint">
					压缩阈值 32,000 · 保留最近 6 条
				</div>
			</aside>
		);
	}
	return (
		<aside className="flex w-[300px] shrink-0 flex-col border-l border-line bg-panel/50">
			<div className="flex h-16 items-center justify-between border-b border-line px-4">
				<div className="flex items-center gap-2">
					<span className={`size-1.5 rounded-full bg-primary ${mode === "idle" ? "" : "animate-breathe"}`} />
					<span className="text-[13px] text-surface-foreground">运行记录</span>
				</div>
				<button className="flex size-7 items-center justify-center rounded-[6px] text-muted hover:bg-raised">
					<span className="icon-[lucide--panel-right-close] size-4" />
				</button>
			</div>

			<div className="min-h-0 flex-1 overflow-hidden p-4">
				<div className="flex items-baseline justify-between">
					<span className="text-[11px] text-muted">{isApproval ? "已暂停，等待你的决定" : "实时 · 第 2 轮"}</span>
					<span className="font-mono text-[11px] tabular-nums text-primary">{isApproval ? "00:12" : "00:04.2"}</span>
				</div>
				<div className="mt-1.5 font-display text-[28px] leading-none tracking-tight">
					{isApproval ? "等待批准" : "正在执行"}
				</div>
				<div className="mt-2 text-[11.5px] leading-5 text-muted">
					{isApproval ? "模型停在 fs_write 之前，批准后会继续同一条历史。" : "模型已发出第 2 轮工具请求，结果回来后继续生成。"}
				</div>

				<div className="mt-5">
					<div className="flex items-baseline justify-between text-[11px]">
						<span className="text-muted">上下文估算</span>
						<span className="font-mono tabular-nums text-surface-foreground">{isApproval ? "4,132 / 32,000" : "3,812 / 32,000"}</span>
					</div>
					<div className="mt-2 h-1.5 overflow-hidden rounded-full bg-raised">
						<div className={`h-full rounded-full bg-primary/80 ${isApproval ? "w-[13%]" : "w-[12%]"}`} />
					</div>
					<div className="mt-1.5 text-[11px] text-faint">{isApproval ? "距压缩阈值还有 27,868 tokens" : "距压缩阈值还有 28,188 tokens"}</div>
				</div>

				<div className="mt-5 border-t border-line pt-3">
					<div className="mb-1 text-[11px] text-faint">事件</div>
					<div className="relative">
						{events.map((event) => (
							<EventRow key={`${event.time}-${event.text}`} event={event} />
						))}
					</div>
				</div>

				{isApproval ? (
					<div className="mt-4 rounded-[8px] border border-primary/25 bg-primary/10 px-3 py-2.5">
						<div className="text-[11px] text-primary">快捷键</div>
						<div className="mt-1 flex items-center justify-between text-[11px] text-muted">
							<span>批准一次</span>
							<span className="font-mono text-surface-foreground">⌘↵</span>
						</div>
						<div className="mt-1 flex items-center justify-between text-[11px] text-muted">
							<span>拒绝</span>
							<span className="font-mono text-surface-foreground">Esc</span>
						</div>
					</div>
				) : null}
			</div>

			<div className="border-t border-line px-4 py-3 text-[11px] leading-4 text-faint">
				压缩阈值 32,000 · 保留最近 6 条
				<br />
				session 20261211-213045
			</div>
		</aside>
	);
}
