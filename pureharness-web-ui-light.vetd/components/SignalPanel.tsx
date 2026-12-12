import { approvalEvents, runEvents, type RunEvent } from "./data";

const kindIcon: Record<RunEvent["kind"], string> = {
	round: "icon-[lucide--refresh-cw]",
	tool: "icon-[lucide--terminal]",
	answer: "icon-[lucide--corner-down-left]",
	approval: "icon-[lucide--shield-alert]",
};

function EventRow({ event }: { event: RunEvent }) {
	const live = event.state === "live" || event.state === "wait";
	const tone =
		event.kind === "answer"
			? "text-success"
			: live
				? "text-primary"
				: "text-muted";
	return (
		<div className="relative flex gap-3 py-1.5 pl-1">
			<span className={`${kindIcon[event.kind]} relative z-10 mt-0.5 size-3.5 shrink-0 bg-panel ${tone}`} />
			<div className="min-w-0">
				<div className="flex items-center gap-2">
					<span className="font-mono text-[11px] tabular-nums text-faint">{event.time}</span>
					{event.state === "live" ? <span className="size-1.5 animate-breathe rounded-full bg-primary" /> : null}
				</div>
				<div className={`mt-0.5 text-[11.5px] leading-4 ${live ? "text-surface-foreground" : "text-muted"}`}>
					{event.text}
				</div>
			</div>
		</div>
	);
}

export function SignalPanel({ mode = "running" }: { mode?: "running" | "approval" | "idle" }) {
	const isApproval = mode === "approval";
	const isIdle = mode === "idle";
	const events = isApproval ? approvalEvents : runEvents;
	const percent = isApproval ? 13 : 12;
	const degrees = percent * 3.6;

	if (isIdle) {
		return (
			<aside className="flex w-[320px] shrink-0 flex-col border-l border-line bg-panel/45">
				<div className="flex h-14 items-center justify-between border-b border-line px-5">
					<div className="flex items-center gap-2">
						<span className="size-1.5 rounded-full bg-faint" />
						<span className="text-[13px] text-surface-foreground">信号面板</span>
					</div>
					<span className="font-mono text-[11px] text-faint">STANDBY</span>
				</div>
				<div className="flex min-h-0 flex-1 flex-col items-center justify-center px-7 text-center">
					<div className="relative flex size-[120px] items-center justify-center rounded-full border border-line">
						<div className="absolute inset-3 animate-orbit rounded-full border border-dashed border-primary/30" />
						<span className="font-display text-[26px] tracking-tight text-faint">0%</span>
					</div>
					<div className="mt-5 text-[13px] text-surface-foreground">还没有信号</div>
					<div className="mt-1.5 text-[11.5px] leading-5 text-muted">发送第一条任务后，轮次、工具调用与上下文占用会在这里形成连续记录。</div>
				</div>
				<div className="border-t border-line px-5 py-3 font-mono text-[11px] leading-4 text-faint">
					压缩阈值 32,000 · 保留最近 6 条
				</div>
			</aside>
		);
	}

	return (
		<aside className="flex w-[320px] shrink-0 flex-col border-l border-line bg-panel/45">
			<div className="flex h-14 items-center justify-between border-b border-line px-5">
				<div className="flex items-center gap-2">
					<span className="size-1.5 animate-breathe rounded-full bg-primary" />
					<span className="text-[13px] text-surface-foreground">信号面板</span>
				</div>
				<span className="font-mono text-[11px] text-primary">{isApproval ? "HELD" : "LIVE"}</span>
			</div>

			<div className="min-h-0 flex-1 overflow-hidden px-5 py-5">
				<div className="flex items-center gap-4">
					<div
						className="relative size-[112px] shrink-0 rounded-full"
						style={{
							background: `conic-gradient(var(--color-primary) 0deg ${degrees}deg, var(--color-raised) ${degrees}deg 360deg)`,
						}}
					>
						<div className="absolute inset-[10px] flex flex-col items-center justify-center rounded-full bg-panel">
							<span className="font-display text-[24px] leading-none tracking-tight">{percent}%</span>
							<span className="mt-1 font-mono text-[11px] text-faint">context</span>
						</div>
					</div>
					<div className="min-w-0">
						<div className="font-display text-[24px] leading-none tracking-tight">
							{isApproval ? "等待批准" : "正在执行"}
						</div>
						<div className="mt-2 font-mono text-[11px] tabular-nums text-muted">
							{isApproval ? "00:12" : "00:04.2"} · 第 2 轮
						</div>
						<div className="mt-1.5 text-[11px] leading-4 text-faint">
							{isApproval ? "模型停在 fs_write 之前" : "fs_read 正在读取 40–120 行"}
						</div>
					</div>
				</div>

				<div className="mt-4 flex items-baseline justify-between border-t border-line pt-3">
					<span className="text-[11px] text-muted">上下文</span>
					<span className="font-mono text-[11px] tabular-nums text-surface-foreground">
						{isApproval ? "4,132" : "3,812"} / 32,000
					</span>
				</div>

				<div className="mt-5">
					<div className="mb-1 flex items-center justify-between">
						<span className="text-[11px] text-faint">事件轨</span>
						<span className="font-mono text-[11px] text-faint">{events.length} events</span>
					</div>
					<div className="relative">
						<div className="absolute bottom-2 left-[8px] top-2 w-px bg-line" />
						{events.map((event) => (
							<EventRow key={`${event.time}-${event.text}`} event={event} />
						))}
					</div>
				</div>

				{isApproval ? (
					<div className="mt-4 rounded-[7px] border border-primary/25 bg-primary/5 px-3 py-2.5">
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

			<div className="border-t border-line px-5 py-3 text-[11px] leading-4 text-faint">
				压缩阈值 32,000 · 保留最近 6 条
				<br />
				session 20261211-213045
			</div>
		</aside>
	);
}
