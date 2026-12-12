export function LightComposer({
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
		<div className="shrink-0 px-6 pb-4 pt-2">
			<div className="mx-auto max-w-[780px]">
				<div
					className={`relative overflow-hidden rounded-[10px] bg-raised/75 shadow-[0_18px_50px_rgba(37,87,255,0.16)] backdrop-blur-xl ${
						blocked ? "opacity-60" : ""
					}`}
				>
					<div className="absolute inset-x-0 top-0 h-[2px] bg-gradient-to-r from-transparent via-primary/70 to-transparent" />
					{mode === "running" ? (
						<div className="absolute inset-x-0 top-0 h-[2px] overflow-hidden">
							<div className="h-[2px] w-1/4 animate-scan bg-primary" />
						</div>
					) : null}
					<div className="px-4 pb-2 pt-3.5">
						<div className="flex min-h-[24px] items-center text-[13.5px] leading-6">
							{blocked ? (
								<span className="flex items-center gap-2 text-muted">
									<span className="icon-[lucide--lock] size-3.5 text-primary" />
									Agent 已暂停 · 等待你处理上面的审批
								</span>
							) : draft ? (
								<span className="text-surface-foreground">{draft}</span>
							) : (
								<span className="text-faint">{placeholder}</span>
							)}
							{mode === "idle" && !draft ? <span className="ml-0.5 inline-block h-4 w-[2px] animate-caret bg-primary" /> : null}
						</div>
					</div>
					<div className="flex h-9 items-center gap-2 border-t border-line/70 px-3">
						<button className="flex h-6 items-center gap-1.5 rounded-[4px] px-1.5 text-[11px] text-muted hover:bg-panel">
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
									blocked ? "bg-line text-faint" : "bg-primary text-primary-foreground shadow-[0_6px_18px_rgba(37,87,255,0.35)]"
								}`}
							>
								<span className="icon-[lucide--arrow-up] size-3.5" />
							</button>
						</div>
					</div>
				</div>
				<div className="mt-1.5 flex items-center justify-between text-[11px] text-faint">
					<span>Enter 发送 · Shift + Enter 换行</span>
					<span className="font-mono tabular-nums">≈ 68 tokens</span>
				</div>
			</div>
		</div>
	);
}
