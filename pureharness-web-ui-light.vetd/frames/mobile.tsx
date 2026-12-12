export const frame = { width: 390, height: 844, title: "浅色移动端" };

import { LightAssistantLabel, LightLoopNode, LightLoopSpine, LightReasoning } from "../components/LightPieces";
import { LightToolCard } from "../components/LightToolCard";

export default function LightMobile() {
	return (
		<div className="relative flex h-full w-full flex-col overflow-hidden bg-surface text-surface-foreground">
			<div className="ph-grid pointer-events-none absolute inset-0 opacity-40" />
			<div className="ph-aura pointer-events-none absolute inset-0" />

			<header className="relative flex h-14 shrink-0 items-center gap-3 border-b border-line px-4">
				<button className="flex size-7 items-center justify-center rounded-[5px] text-muted">
					<span className="icon-[lucide--menu] size-4" />
				</button>
				<div className="min-w-0">
					<div className="truncate font-display text-[14px] font-semibold">统计 llm 包代码量</div>
					<div className="mt-0.5 font-mono text-[11px] text-faint">第 2 轮 · 20261211-213045</div>
				</div>
				<div className="ml-auto flex items-center gap-2">
					<span className="size-1.5 animate-breathe rounded-full bg-primary" />
					<button className="flex size-7 items-center justify-center rounded-[5px] text-muted">
						<span className="icon-[lucide--activity] size-4" />
					</button>
				</div>
			</header>

			<div className="ph-scroll relative min-h-0 flex-1 overflow-hidden px-4 py-3">
				<div className="flex flex-col gap-3">
					<div className="flex justify-end">
						<div className="max-w-[300px]">
							<div className="rounded-[8px] bg-bone px-3.5 py-2.5 text-[12.5px] leading-5 text-bone-foreground shadow-[0_12px_28px_rgba(20,21,23,0.16)]">
								统计一下 llm 包有几个 Java 类、总共多少行代码。
							</div>
							<div className="mt-1 text-right font-mono text-[11px] text-faint">22:14</div>
						</div>
					</div>

					<div className="space-y-2">
						<LightAssistantLabel round="第 1 轮" time="22:14:06" />
						<p className="text-[13px] leading-6 text-surface-foreground/95">
							18 个 Java 类、2,056 行。主代码 13 个类 / 1,417 行，测试代码 5 个类 / 639 行。
						</p>
					</div>

					<div className="flex justify-end">
						<div className="max-w-[300px]">
							<div className="rounded-[8px] bg-bone px-3.5 py-2.5 text-[12.5px] leading-5 text-bone-foreground shadow-[0_12px_28px_rgba(20,21,23,0.16)]">
								那 SSE 的解析逻辑主要在哪个类？只读关键文件。
							</div>
							<div className="mt-1 text-right font-mono text-[11px] text-faint">22:15</div>
						</div>
					</div>

					<div className="space-y-2">
						<LightAssistantLabel round="第 2 轮" time="22:15:21" />
						<LightReasoning live text="先确认 SseStream 与 OpenAiChatModel 的调用关系…" />
						<LightLoopSpine>
							<LightLoopNode tone="success">
								<LightToolCard name="fs_grep" args="SseStream|data:" status="success" duration="41ms" />
							</LightLoopNode>
							<LightLoopNode tone="running">
								<LightToolCard name="fs_read" args="SseStream.java · 40–120" status="running" duration="" />
							</LightLoopNode>
						</LightLoopSpine>
						<p className="text-[13px] leading-6 text-surface-foreground/95">
							读取入口集中在 <span className="font-mono text-[11px] text-primary">SseStream</span>：构造时预读第一条{" "}
							<span className="font-mono text-[11px] text-primary">data:</span>，之后{" "}
							<span className="font-mono text-[11px] text-primary">next()</span> 只消费缓存
							<span className="ml-0.5 inline-block h-3.5 w-[2px] animate-caret bg-primary align-middle" />
						</p>
					</div>
				</div>
			</div>

			<div className="relative shrink-0 border-t border-line bg-panel/40 px-4 pb-4 pt-2">
				<div className="mb-2 flex items-center justify-between font-mono text-[11px] text-faint">
					<span className="flex items-center gap-1.5 text-primary">
						<span className="size-1 animate-breathe rounded-full bg-primary" />
						ROUND 02 · 00:04.2
					</span>
					<span>3,812 / 32,000</span>
				</div>
				<div className="flex items-end gap-2 rounded-[9px] bg-raised/80 p-2 shadow-[0_14px_36px_rgba(37,87,255,0.16)] backdrop-blur-xl">
					<div className="min-w-0 flex-1 py-1 text-[12px] leading-5 text-faint">继续追问…</div>
					<button className="flex size-7 shrink-0 items-center justify-center rounded-full border border-line text-muted">
						<span className="icon-[lucide--square] size-2.5 fill-current" />
					</button>
					<button className="flex size-7 shrink-0 items-center justify-center rounded-full bg-primary text-primary-foreground shadow-[0_5px_14px_rgba(37,87,255,0.3)]">
						<span className="icon-[lucide--arrow-up] size-3.5" />
					</button>
				</div>
				<div className="mt-1.5 flex items-center justify-between text-[11px] text-faint">
					<span className="flex items-center gap-1">
						<span className="icon-[lucide--shield-check] size-3 text-primary" />
						变更前确认
					</span>
					<span>≈ 68 tokens</span>
				</div>
			</div>
		</div>
	);
}
