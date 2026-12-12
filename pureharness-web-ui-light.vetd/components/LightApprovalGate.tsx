export function LightApprovalGate() {
	const lines = [
		{ no: "1", mark: "+", text: "# llm 包统计" },
		{ no: "2", mark: "+", text: "" },
		{ no: "3", mark: "+", text: "主代码 13 个类 / 1,417 行；测试代码 5 个类 / 639 行。" },
		{ no: "4", mark: "+", text: "合计 18 个类 / 2,056 行。" },
		{ no: "5", mark: "+", text: "" },
		{ no: "6", mark: "+", text: "统计范围：src/main/java/cn/codez/pureharness/llm" },
	];
	return (
		<div className="overflow-hidden rounded-[8px] border border-primary/35 bg-approval-surface">
			<div className="flex items-center gap-2.5 border-b border-primary/20 px-4 py-3">
				<span className="icon-[lucide--shield-alert] size-4 text-primary" />
				<div>
					<div className="text-[13px] font-medium text-surface-foreground">需要你的批准</div>
					<div className="mt-0.5 text-[11px] text-muted">模型请求写入工作区文件</div>
				</div>
				<span className="ml-auto rounded-[3px] bg-primary/12 px-2 py-0.5 text-[11px] text-primary">高风险 · 写入</span>
			</div>
			<div className="px-4 py-3">
				<div className="flex items-center gap-2 font-mono text-[11px]">
					<span className="text-faint">tool</span>
					<span className="text-surface-foreground">fs_write</span>
					<span className="text-line">/</span>
					<span className="text-muted">docs/llm-stats.md</span>
					<span className="ml-auto text-[11px] text-faint">新增文件</span>
				</div>
				<div className="mt-2.5 overflow-hidden rounded-[6px] border border-primary/10 bg-raised/80 py-2 font-mono text-[11px] leading-[19px]">
					{lines.map((line) => (
						<div key={line.no} className="grid grid-cols-[28px_14px_1fr] px-2">
							<span className="text-right text-faint/70">{line.no}</span>
							<span className="text-center text-success">{line.mark}</span>
							<span className="text-muted">{line.text || " "}</span>
						</div>
					))}
				</div>
				<div className="mt-2 text-[11px] leading-4 text-muted">
					将写入 6 行文本。该操作会修改工作区，批准后无法从对话历史撤销。
				</div>
			</div>
			<div className="flex items-center gap-2 border-t border-primary/15 bg-primary/[0.04] px-4 py-2.5">
				<span className="text-[11px] text-muted">拒绝后，模型会收到反馈并换方案</span>
				<div className="ml-auto flex items-center gap-2">
					<button className="h-7 rounded-[4px] border border-line bg-raised px-2.5 text-[11px] text-muted hover:text-surface-foreground">
						拒绝 <span className="ml-1 font-mono text-[11px] text-faint">Esc</span>
					</button>
					<button className="h-7 rounded-[4px] border border-primary/25 bg-raised px-2.5 text-[11px] text-surface-foreground hover:border-primary/50">
						本会话都允许
					</button>
					<button className="h-7 rounded-[4px] bg-primary px-3 text-[11px] font-medium text-primary-foreground shadow-[0_6px_16px_rgba(37,87,255,0.28)]">
						允许一次 <span className="ml-1 font-mono text-[11px] opacity-75">⌘↵</span>
					</button>
				</div>
			</div>
		</div>
	);
}
