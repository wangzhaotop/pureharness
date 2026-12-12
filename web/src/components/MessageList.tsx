import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import { Brain, Copy, CornerDownLeft, RotateCcw, TriangleAlert } from "lucide-react";
import type { ChatItem, PendingApproval } from "../types";
import { formatClock } from "../lib";
import { ApprovalCard } from "./ApprovalCard";
import { ToolCard } from "./ToolCard";
import { Logo } from "./Logo";

interface MessageListProps {
  items: ChatItem[];
  approvalBusy: boolean;
  onDecision: (approval: PendingApproval, decision: "allow" | "deny" | "always") => void;
}

export function MessageList({ items, approvalBusy, onDecision }: MessageListProps) {
  return (
    <div className="thread">
      {items.map((item) =>
        item.kind === "user" ? (
          <div className="user-row" key={item.id}>
            <div className="user-bubble-wrap">
              <div className="user-bubble">{item.content}</div>
              {item.time ? <div className="user-time">{formatClock(item.time)}</div> : null}
            </div>
          </div>
        ) : (
          <article className="assistant" key={item.id}>
            <div className="assistant-label">
              <Logo size={14} />
              <span className="assistant-brand">pureharness</span>
              <span className="hairline" />
              <span className="mono faint">
                第 {item.round} 轮 · {item.startedAt ? formatClock(item.startedAt) : "历史会话"}
              </span>
            </div>

            {item.reasoning ? (
              <details className="reasoning" open={item.status === "streaming" || item.status === "waiting"}>
                <summary>
                  <Brain size={13} />
                  <span>{item.status === "streaming" || item.status === "waiting" ? "思考中" : "思考摘要"}</span>
                  {item.status === "streaming" ? <span className="pulse-dot" /> : null}
                </summary>
                <p>{item.reasoning}</p>
              </details>
            ) : null}

            {item.tools.length || item.approval ? (
              <div className="loop-spine">
                {item.tools.map((tool) => (
                  <div className={`loop-node node-${tool.status}`} key={tool.id}>
                    <ToolCard tool={tool} />
                  </div>
                ))}
                {item.approval ? (
                  <div className="loop-node node-waiting">
                    <ApprovalCard
                      approval={item.approval}
                      busy={approvalBusy}
                      onDecision={(decision) => onDecision(item.approval!, decision)}
                    />
                  </div>
                ) : null}
              </div>
            ) : null}

            {item.events.map((event, index) => (
              <div className={`system-event event-${event.kind}`} key={`${item.id}-event-${index}`}>
                <TriangleAlert size={13} />
                <span>{event.text}</span>
              </div>
            ))}

            {item.content ? (
              <div className="answer">
                <ReactMarkdown remarkPlugins={[remarkGfm]}>{item.content}</ReactMarkdown>
                {item.status === "streaming" ? <span className="stream-caret" /> : null}
              </div>
            ) : item.status === "streaming" && item.tools.length === 0 ? (
              <div className="stream-wait">
                <span className="pulse-dot" />
                等待模型响应…
              </div>
            ) : null}

            {item.status === "error" ? (
              <div className="error-band">
                <TriangleAlert size={14} />
                <div>
                  <strong>本轮中断</strong>
                  <p>{item.error ?? "未知错误"}</p>
                </div>
              </div>
            ) : null}

            {item.status === "cancelled" ? (
              <div className="system-event event-cancelled">
                <CornerDownLeft size={13} />
                <span>已停止本轮生成。已产生的消息仍保留在历史里。</span>
              </div>
            ) : null}

            {item.content && item.status === "done" ? (
              <div className="message-actions">
                <button
                  className="text-action"
                  onClick={() => {
                    void navigator.clipboard?.writeText(item.content);
                  }}
                >
                  <Copy size={12} /> 复制
                </button>
                <button className="text-action" disabled>
                  <RotateCcw size={12} /> 重试
                </button>
              </div>
            ) : null}
          </article>
        ),
      )}
    </div>
  );
}
