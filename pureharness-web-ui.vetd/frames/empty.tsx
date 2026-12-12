export const frame = { width: 1440, height: 900, title: "空状态与示例任务" };

import { Composer } from "../components/Composer";
import { DesktopShell, WorkspaceHeader } from "../components/DesktopShell";

const loop = [
	{ icon: "icon-[lucide--brain]", label: "模型", note: "流式思考与决策" },
	{ icon: "icon-[lucide--terminal]", label: "工具", note: "按风险执行或审批" },
	{ icon: "icon-[lucide--corner-down-left]", label: "回填", note: "结果成为 tool 消息" },
	{ icon: "icon-[lucide--refresh-cw]", label: "继续", note: "直到不再请求工具" },
];

const starters = [
	{ icon: "icon-[lucide--file-code]", title: "读一遍 AgentLoop.java，解释第 4 步为什么是支点", tag: "fs_read" },
	{ icon: "icon-[lucide--folder-search]", title: "统计 llm 包的 Java 类数与总行数", tag: "fs_glob · run_command" },
	{ icon: "icon-[lucide--search]", title: "找出 docs 里所有讲 SSE 的段落并做对比", tag: "fs_grep" },
];

export default function Empty() {
	return (
		<DesktopShell inspector="idle">
			<WorkspaceHeader
				title="新会话"
				sessionId="20261211-220118"
				meta="未发送 · 0 条消息"
				state="idle"
				status="就绪"
			/>
			<div className="ph-scroll min-h-0 flex-1 overflow-hidden">
				<div className="mx-auto flex h-full max-w-[760px] flex-col justify-center px-2 pb-2">
					<div className="flex items-center gap-2 text-[11px] text-faint">
						<span className="icon-[lucide--orbit] size-4 text-primary" />
						一台把 Agent 内部摊开的工作台
					</div>
					<h1 className="mt-4 font-display text-[46px] font-medium leading-[1.08] tracking-tight">
						让循环可见。
					</h1>
					<p className="mt-3 max-w-[520px] text-[14px] leading-7 text-muted">
						对话、工具调用、审批与上下文压缩发生在同一张工作台上。每一步都有迹可循，每条结果都能回到历史。
					</p>

					<div className="mt-9 w-full max-w-[720px]">
						<div className="relative grid grid-cols-4 gap-3">
							<div className="absolute left-[12.5%] right-[12.5%] top-[9px] h-px bg-primary/25" />
							{loop.map((item, index) => (
								<div key={item.label} className="relative flex flex-col items-center text-center">
									<div className="relative z-10 flex size-[18px] items-center justify-center bg-surface text-primary">
										<span className={`${item.icon} size-[18px]`} />
									</div>
									<div className="mt-2 text-[12.5px] text-surface-foreground">{item.label}</div>
									<div className="mt-0.5 text-[11px] leading-4 text-faint">{item.note}</div>
									{index < loop.length - 1 ? (
										<span className="icon-[lucide--chevron-right] absolute -right-3 top-[15px] size-3 text-primary/50" />
									) : null}
								</div>
							))}
						</div>
						<div className="mt-3 text-center font-mono text-[11px] text-faint">
							result → history → model，循环直到模型不再请求工具
						</div>
					</div>

					<div className="mt-8 w-full max-w-[720px]">
						<div className="mb-1 text-[11px] text-faint">从这些开始</div>
						<div className="border-t border-line/70">
							{starters.map((item) => (
								<button
									key={item.title}
									className="group flex w-full items-center gap-3 border-b border-line/70 py-3 text-left hover:bg-panel/40"
								>
									<span className={`${item.icon} size-4 shrink-0 text-primary`} />
									<span className="text-[12.5px] text-surface-foreground">{item.title}</span>
									<span className="ml-auto hidden shrink-0 font-mono text-[11px] text-faint md:block">{item.tag}</span>
									<span className="icon-[lucide--arrow-right] size-3.5 shrink-0 text-faint group-hover:text-primary" />
								</button>
							))}
						</div>
					</div>
				</div>
			</div>
			<Composer placeholder="输入任务，或从上面挑一个开始…" />
		</DesktopShell>
	);
}
