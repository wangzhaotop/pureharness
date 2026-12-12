export const frame = { width: 390, height: 844, title: "移动端对话" };

import { AssistantLabel, LoopNode, LoopSpine, Reasoning } from "../components/ChatPieces";
import { ToolCard } from "../components/ToolCard";

export default function Mobile() {
	return (
		<div className="relative flex h-full w-full flex-col overflow-hidden bg-surface text-surface-foreground">
			<div className="ph-grain pointer-events-none absolute inset-0 opacity-[0.035]" />

			<header className="relative flex h-[56px] shrink-0 items-center gap-3 border-b border-line px-4">
				<button className="flex size-7 items-center justify-center rounded-[6px] text-muted">
					<span className="icon-[lucide--menu] size-4" />
				</button>
				<div className="min-w-0">
					<div className="truncate text-[13px] text-surface-foreground">统计 llm 包代码量</div>
					<div className="mt-0.5 font-mono text-[11px] text-faint">20261211-213045 · 第 2 轮</div>
				</div>
				<div className="ml-auto flex items-center gap-2">
					<span className="size-1.5 animate-breathe rounded-full bg-primary" />
					<button className="flex size-7 items-center justify-center rounded-[6px] text-muted">
						<span className="icon-[lucide--activity] size-4" />
					</button>
				</div>
			</header>

			<div className="ph-scroll relative min-h-0 flex-1 overflow-hidden px-4 py-4">
				<div className="flex flex-col gap-4">
					<div className="flex justify-end">
						<div className="max-w-[300px]">
							<div className="rounded-[10px] bg-bone px-3.5 py-2.5 text-[12.5px] leading-5 text-bone-foreground shadow-[0_8px_24px_rgba(0,0,0,0.22)]">
								统计一下 llm 包有几个 Java 类、总共多少行代码。
							</div>
							<div className="mt-1 text-right font-mono text-[11px] text-faint">22:14</div>
						</div>
					</div>

					<div className="space-y-2">
						<AssistantLabel round="第 1 轮" time="22:14:06" />
						<p className="text-[13px] leading-6 text-surface-foreground/95">
							18 个 Java 类、2,056 行。主代码 13 个类 / 1,417 行，测试代码 5 个类 / 639 行。
						</p>
					</div>

					<div className="flex justify-end">
						<div className="max-w-[300px]">
							<div className="rounded-[10px] bg-bone px-3.5 py-2.5 text-[12.5px] leading-5 text-bone-foreground shadow-[0_8px_24px_rgba(0,0,0,0.22)]">
								那 SSE 的解析逻辑主要在哪个类？只读关键文件。
							</div>
							<div className="mt-1 text-right font-mono text-[11px] text-faint">22:15</div>
						</div>
					</div>

					<div className="space-y-2">
						<AssistantLabel round="第 2 轮" time="22:15:21" />
						<Reasoning live text="先确认 SseStream 与 OpenAiChatModel 的调用关系…" />
						<LoopSpine>
							<LoopNode tone="success">
								<ToolCard name="fs_grep" args="SseStream|data:" status="success" duration="41ms" />
							</LoopNode>
							<LoopNode tone="running">
								<ToolCard name="fs_read" args="SseStream.java · 40–120" status="running" duration="" />
							</LoopNode>
						</LoopSpine>
						<p className="text-[13px] leading-6 text-surface-foreground/95">
							读取入口集中在 <span className="font-mono text-[11px] text-primary">SseStream</span>：构造时预读第一条{" "}
							<span className="font-mono text-[11px] text-primary">data:</span>，之后{" "}
							<span className="font-mono text-[11px] text-primary">next()</span> 只消费缓存
							<span className="ml-0.5 inline-block h-3.5 w-[2px] animate-caret bg-primary align-middle" />
						</p>
					</div>
				</div>
			</div>

			<div className="relative shrink-0 border-t border-line bg-panel/60 px-3 pb-4 pt-2">
				<div className="flex items-end gap-2 rounded-[12px] bg-raised p-2 shadow-[0_16px_40px_rgba(0,0,0,0.4)]">
					<div className="min-w-0 flex-1 py-1 text-[12px] leading-5 text-faint">继续追问…</div>
					<button className="flex size-7 shrink-0 items-center justify-center rounded-full border border-line text-muted">
						<span className="icon-[lucide--square] size-2.5 fill-current" />
					</button>
					<button className="flex size-7 shrink-0 items-center justify-center rounded-full bg-primary text-primary-foreground">
						<span className="icon-[lucide--arrow-up] size-3.5" />
					</button>
				</div>
				<div className="mt-1.5 flex items-center justify-between text-[11px] text-faint">
					<span className="flex items-center gap-1">
						<span className="icon-[lucide--shield-check] size-3 text-primary" />
						变更前确认
					</span>
					<span className="font-mono tabular-nums">≈ 3.8k tokens</span>
				</div>
			</div>
		</div>
	);
}
