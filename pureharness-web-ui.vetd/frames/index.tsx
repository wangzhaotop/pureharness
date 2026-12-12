export const frame = { width: 1440, height: 900, title: "主对话工作台" };

import { AssistantLabel, LoopNode, LoopSpine, Reasoning, UserMessage } from "../components/ChatPieces";
import { Composer } from "../components/Composer";
import { DesktopShell, WorkspaceHeader } from "../components/DesktopShell";
import { ToolCard } from "../components/ToolCard";

export default function Index() {
	return (
		<DesktopShell>
			<WorkspaceHeader
				title="统计 llm 包代码量"
				sessionId="20261211-213045"
				meta="10 条消息 · ≈ 3.8k tokens"
				status="运行中 · 第 2 轮 · 00:04"
			/>
			<div className="ph-scroll min-h-0 flex-1 overflow-hidden">
				<div className="mx-auto flex max-w-[760px] flex-col gap-3 px-2 py-3">
					<UserMessage time="22:14">统计 llm 包的 Java 类数和总行数，按主代码 / 测试代码分开。</UserMessage>

					<div className="space-y-2">
						<AssistantLabel round="第 1 轮" time="22:14:06" />
						<Reasoning summary="先找文件，再统计行数" />
						<LoopSpine>
							<LoopNode tone="error">
								<ToolCard
									name="fs_read"
									args="src/main/java/.../llm · 目录"
									status="error"
									duration=""
								/>
							</LoopNode>
							<LoopNode tone="success">
								<ToolCard
									name="run_command"
									args="find llm -name '*.java' -exec wc -l {} +"
									status="success"
									duration="214ms"
									open
								>
									<div className="grid grid-cols-[52px_1fr] gap-x-3">
										<span className="text-right text-faint">151</span>
										<span>MockChatModel.java</span>
										<span className="text-right text-faint">119</span>
										<span>ModelConfig.java</span>
										<span className="text-right text-faint">…</span>
										<span className="text-faint">另有 11 个文件 · 合计 1,417 行</span>
									</div>
								</ToolCard>
							</LoopNode>
						</LoopSpine>

						<p className="max-w-[680px] pt-0.5 text-[14px] leading-7 text-surface-foreground/95">
							统计完成。包共 <span className="font-medium text-surface-foreground">18 个 Java 类、2,056 行</span>
							：主代码 13 类 / 1,417 行，测试 5 类 / 639 行。
						</p>
					</div>

					<UserMessage time="22:15">那 SSE 的解析逻辑主要在哪个类？只读关键文件，别展开太多。</UserMessage>

					<div className="space-y-2">
						<AssistantLabel round="第 2 轮" time="22:15:21" />
						<Reasoning live text="先确认 SseStream 与 OpenAiChatModel 的调用关系，再只读关键段落…" />
						<LoopSpine>
							<LoopNode tone="success">
								<ToolCard name="fs_grep" args="SseStream|data: · src/main/java/.../llm" status="success" duration="41ms" />
							</LoopNode>
							<LoopNode tone="running">
								<ToolCard
									name="fs_read"
									args="SseStream.java · offset 40, limit 80"
									status="running"
									duration=""
									open
								>
									<div className="flex items-center gap-2 text-[11px] text-primary">
										<span className="size-1 animate-breathe rounded-full bg-primary" />
										正在读取第 40–120 行…
									</div>
								</ToolCard>
							</LoopNode>
						</LoopSpine>
						<p className="max-w-[680px] text-[14px] leading-7 text-surface-foreground/95">
							我先读 <span className="font-mono text-[11px] text-primary">SseStream</span> 的构造器和{" "}
							<span className="font-mono text-[11px] text-primary">next()</span> 两段，确认预读那条{" "}
							<span className="font-mono text-[11px] text-primary">data:</span> 是在哪里缓存的
							<span className="ml-0.5 inline-block h-4 w-[2px] animate-caret bg-primary align-middle" />
						</p>
					</div>
				</div>
			</div>
			<Composer mode="running" draft="顺便把 SseStream 的预读逻辑画出来" />
		</DesktopShell>
	);
}
