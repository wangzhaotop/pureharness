import { useEffect } from "react";
import { ShieldAlert } from "lucide-react";
import type { PendingApproval } from "../types";
import { parseToolArgs, riskLabel } from "../lib";

interface ApprovalCardProps {
  approval: PendingApproval;
  busy: boolean;
  onDecision: (decision: "allow" | "deny" | "always") => void;
}

export function ApprovalCard({ approval, busy, onDecision }: ApprovalCardProps) {
  const parsed = parseToolArgs(approval.args);
  const path = typeof parsed.path === "string" ? parsed.path : "";
  const content = typeof parsed.content === "string" ? parsed.content : "";
  const preview = content.split("\n").slice(0, 7);

  return (
    <div className="approval-card">
      <div className="approval-head">
        <ShieldAlert size={16} className="accent-icon" />
        <div>
          <div className="approval-title">需要你的批准</div>
          <div className="approval-subtitle">模型请求写入工作区文件</div>
        </div>
        <span className="risk-badge">{riskLabel(approval.risk)}</span>
      </div>

      <div className="approval-body">
        <div className="approval-tool-row">
          <span className="muted">tool</span>
          <span className="mono strong">{approval.tool}</span>
          <span className="faint">/</span>
          <span className="mono">{path || approval.args}</span>
          <span className="approval-file-kind">{path ? "写入目标" : "参数"}</span>
        </div>

        {content ? (
          <div className="diff-preview">
            {preview.map((line, index) => (
              <div className="diff-line" key={index}>
                <span className="diff-number">{index + 1}</span>
                <span className="diff-plus">+</span>
                <span>{line || " "}</span>
              </div>
            ))}
          </div>
        ) : (
          <pre className="approval-json">{approval.args}</pre>
        )}

        <div className="approval-note">
          {content
            ? `将写入 ${content.length} 个字符。该操作会修改工作区，批准后无法从对话历史撤销。`
            : "该工具会修改工作区或执行命令，批准后才会继续。"}
        </div>
      </div>

      <div className="approval-actions">
        <span className="approval-hint">拒绝后，模型会收到反馈并换方案</span>
        <div className="approval-buttons">
          <button className="button ghost" disabled={busy} onClick={() => onDecision("deny")}>
            拒绝 <kbd>Esc</kbd>
          </button>
          <button className="button outline" disabled={busy} onClick={() => onDecision("always")}>
            本会话都允许
          </button>
          <button className="button primary" disabled={busy} onClick={() => onDecision("allow")}>
            {busy ? "提交中…" : "允许一次"} <kbd>⌘↵</kbd>
          </button>
        </div>
      </div>
    </div>
  );
}
