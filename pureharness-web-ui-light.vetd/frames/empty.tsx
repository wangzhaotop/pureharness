export const frame = { width: 1440, height: 900, title: "浅色光轨空状态" };

import { LightComposer } from "../components/LightComposer";
import { LightShell, LightHeader } from "../components/LightShell";
import { OrbitDiagram } from "../components/OrbitDiagram";

const starters = [
	{ icon: "icon-[lucide--file-code]", title: "读一遍 AgentLoop.java，解释第 4 步为什么是支点", tag: "fs_read" },
	{ icon: "icon-[lucide--folder-search]", title: "统计 llm 包的 Java 类数与总行数", tag: "fs_glob · run_command" },
	{ icon: "icon-[lucide--search]", title: "找出 docs 里所有讲 SSE 的段落并做对比", tag: "fs_grep" },
];

export default function LightEmpty() {
	return (
		<LightShell mode="idle">
			<LightHeader
				title="新会话"
				sessionId="20261211-220118"
				meta="未发送 · 0 条"
				state="idle"
				status="STANDBY"
			/>
			<div className="min-h-0 flex-1 overflow-hidden px-8">
				<div className="mx-auto flex h-full max-w-[820px] items-center gap-10">
					<div className="min-w-0 flex-1">
						<div className="flex items-center gap-2 text-[11px] text-muted">
							<span className="icon-[lucide--orbit] size-4 text-primary" />
							一台把 Agent 内部摊开的工作台
						</div>
						<h1 className="mt-4 font-display text-[58px] font-semibold leading-[0.95] tracking-tight">
							让循环
							<br />
							可见。
						</h1>
						<p className="mt-4 max-w-[380px] text-[13.5px] leading-7 text-muted">
							对话、工具调用、审批与上下文压缩发生在同一张工作台上。每一步都有迹可循，每条结果都能回到历史。
						</p>

						<div className="mt-7 max-w-[430px]">
							<div className="mb-1 flex items-center gap-2 text-[11px] text-faint">
								<span className="h-px w-5 bg-primary/50" />
								从这些开始
							</div>
							<div className="border-t border-line">
								{starters.map((item) => (
									<button
										key={item.title}
										className="group flex w-full items-center gap-2.5 border-b border-line py-2.5 text-left hover:bg-raised/60"
									>
										<span className={`${item.icon} size-3.5 shrink-0 text-primary`} />
										<span className="min-w-0 truncate text-[12px] text-surface-foreground">{item.title}</span>
										<span className="ml-auto hidden shrink-0 font-mono text-[11px] text-faint xl:block">{item.tag}</span>
										<span className="icon-[lucide--arrow-up-right] size-3.5 shrink-0 text-faint group-hover:text-primary" />
									</button>
								))}
							</div>
						</div>
					</div>

					<div className="relative hidden shrink-0 lg:block">
						<div className="absolute -inset-10 rounded-full bg-[radial-gradient(circle,rgba(37,87,255,0.10),transparent_66%)]" />
						<OrbitDiagram />
					</div>
				</div>
			</div>
			<LightComposer placeholder="输入任务，或从上面挑一个开始…" />
		</LightShell>
	);
}
