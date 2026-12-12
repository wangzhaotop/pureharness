export const frame = { width: 1440, height: 900, title: "浅色审批状态" };

import { LightApprovalGate } from "../components/LightApprovalGate";
import { LightAssistantLabel, LightLoopNode, LightLoopSpine, LightReasoning, LightUserMessage } from "../components/LightPieces";
import { LightComposer } from "../components/LightComposer";
import { LightShell, LightHeader } from "../components/LightShell";
import { LightToolCard } from "../components/LightToolCard";

export default function LightApproval() {
	return (
		<LightShell mode="approval">
			<LightHeader
				title="写入 llm 统计文档"
				sessionId="20261211-213045"
				meta="16 条消息 · ≈ 4.1k"
				state="approval"
				status="HELD · APPROVAL · 00:12"
			/>
			<div className="ph-scroll min-h-0 flex-1 overflow-hidden">
				<div className="mx-auto flex max-w-[780px] flex-col gap-3 px-2 py-3">
					<LightUserMessage time="22:15">
						把刚才的统计写成 <span className="font-mono text-[12px]">docs/llm-stats.md</span>，开头加一段结论。
					</LightUserMessage>

					<div className="space-y-2">
						<LightAssistantLabel round="第 2 轮" time="22:16:02" />
						<LightReasoning summary="先确认目标文件是否已存在，再发起写入" />
						<LightLoopSpine>
							<LightLoopNode tone="success">
								<LightToolCard name="fs_glob" args="docs/**/*.md" status="success" duration="22ms" />
							</LightLoopNode>
							<LightLoopNode tone="running">
								<LightApprovalGate />
							</LightLoopNode>
						</LightLoopSpine>
						<p className="max-w-[700px] text-[13.5px] leading-7 text-surface-foreground/90">
							目标文件不存在，这次会新建 <span className="font-mono text-[11px] text-primary">docs/llm-stats.md</span>
							，不会覆盖已有内容。批准后我会写入并回填工具结果。
						</p>
					</div>
				</div>
			</div>
			<LightComposer mode="blocked" />
		</LightShell>
	);
}
