export const frame = { width: 1440, height: 900, title: "审批确认状态" };

import { ApprovalGate } from "../components/ApprovalGate";
import { AssistantLabel, LoopNode, LoopSpine, Reasoning, UserMessage } from "../components/ChatPieces";
import { Composer } from "../components/Composer";
import { DesktopShell, WorkspaceHeader } from "../components/DesktopShell";
import { ToolCard } from "../components/ToolCard";

export default function Approval() {
	return (
		<DesktopShell inspector="approval">
			<WorkspaceHeader
				title="写入 llm 统计文档"
				sessionId="20261211-213045"
				meta="16 条消息 · ≈ 4.1k tokens"
				state="approval"
				status="等待审批 · 00:12"
			/>
			<div className="ph-scroll min-h-0 flex-1 overflow-hidden">
				<div className="mx-auto flex max-w-[760px] flex-col gap-5 px-2 py-6">
					<UserMessage time="22:15">
						把刚才的统计写成 <span className="font-mono text-[12px]">docs/llm-stats.md</span>，开头加一段结论。
					</UserMessage>

					<div className="space-y-2.5">
						<AssistantLabel round="第 2 轮" time="22:16:02" />
						<Reasoning summary="先确认目标文件是否已存在，再发起写入" />
						<LoopSpine>
							<LoopNode tone="success">
								<ToolCard name="fs_glob" args="docs/**/*.md" status="success" duration="22ms" />
							</LoopNode>
							<LoopNode tone="running">
								<ApprovalGate />
							</LoopNode>
						</LoopSpine>
						<p className="max-w-[680px] text-[13.5px] leading-7 text-surface-foreground/90">
							目标文件不存在，这次会新建 <span className="font-mono text-[11px] text-primary">docs/llm-stats.md</span>
							，不会覆盖已有内容。批准后我会写入并回填工具结果。
						</p>
					</div>
				</div>
			</div>
			<Composer mode="blocked" />
		</DesktopShell>
	);
}
