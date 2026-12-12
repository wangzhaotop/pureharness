export function Composer({
	mode = "idle",
	draft = "",
	placeholder = "输入任务，或从上面挑一个开始…",
}: {
	mode?: "idle" | "running" | "blocked";
	draft?: string;
	placeholder?: string;
}) {
	const blocked = mode === "blocked";
	return (
		<div className="shrink-0 px-8 pb-5 pt-3">
			<div className="mx-auto max-w-[760px]">
				<div
					className={`relative overflow-hidden rounded-[13px] bg-raised shadow-[0_24px_60px_rgba(0,0,0,0.5)] ${
						blocked ? "opacity-55" : ""
					}`}
				>
					{mode === "running" ? (
						<div className="absolute inset-x-0 top-0 h-px overflow-hidden bg-primary/15">
							<div className="h-px w-1/3 animate-scan bg-primary" />
						</div>
					) : null}
					<div className="px-4 pb-2 pt-3.5">
						<div className="flex min-h-[24px] items-center text-[13.5px] leading-6">
							{blocked ? (
								<span className="flex items-center gap-2 text-muted">
									<span className="icon-[lucide--lock] size-3.5" />
									Agent 已暂停 · 等待你处理上面的审批
								</span>
							) : draft ? (
								<span className="text-surface-foreground">{draft}</span>
							) : (
								<span className="text-faint">{placeholder}</span>
							)}
							{mode === "idle" && !draft ? <span className="ml-0.5 inline-block h-4 w-px animate-caret bg-primary" /> : null}
						</div>
					</div>
					<div className="flex h-9 items-center gap-2 border-t border-line/60 px-3">
						<button className="flex h-6 items-center gap-1.5 rounded-[5px] px-1.5 text-[11px] text-muted hover:bg-surface">
							<span className="icon-[lucide--shield-check] size-3.5 text-primary" />
							变更前确认
							<span className="icon-[lucide--chevron-down] size-3" />
						</button>
						<span className="h-3 w-px bg-line" />
						<div className="flex items-center gap-1.5 text-[11px] text-muted">
							<span className="size-1 rounded-full bg-success" />
							deepseek-chat
						</div>
						<div className="ml-auto flex items-center gap-2">
							<span className="hidden text-[11px] text-faint sm:block">⌘↵ 发送</span>
							{mode === "running" ? (
								<button className="flex size-7 items-center justify-center rounded-full border border-line text-surface-foreground hover:border-danger/60 hover:text-danger">
									<span className="icon-[lucide--square] size-3 fill-current" />
								</button>
							) : null}
							<button
								className={`flex size-7 items-center justify-center rounded-full ${
									blocked ? "bg-line text-faint" : "bg-primary text-primary-foreground hover:bg-primary/90"
								}`}
							>
								<span className="icon-[lucide--arrow-up] size-3.5" />
							</button>
						</div>
					</div>
				</div>
				<div className="mt-2 flex items-center justify-between text-[11px] text-faint">
					<span>Enter 发送 · Shift + Enter 换行</span>
					<span className="font-mono tabular-nums">≈ 68 tokens</span>
				</div>
			</div>
		</div>
	);
}
