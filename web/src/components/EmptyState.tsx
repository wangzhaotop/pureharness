import { ArrowUpRight, FileCode2, FolderSearch, Search } from "lucide-react";
import { OrbitDiagram } from "./OrbitDiagram";

const starters = [
  { icon: FileCode2, title: "读一遍 AgentLoop.java，解释第 4 步为什么是支点", tag: "fs_read" },
  { icon: FolderSearch, title: "统计 llm 包的 Java 类数与总行数", tag: "fs_glob · run_command" },
  { icon: Search, title: "找出 docs 里所有讲 SSE 的段落并做对比", tag: "fs_grep" },
];

export function EmptyState({ onPick }: { onPick: (prompt: string) => void }) {
  return (
    <div className="empty-state">
      <div className="empty-copy">
        <div className="empty-kicker">
          <span className="status-dot is-live" />
          一台把 Agent 内部摊开的工作台
        </div>
        <h2>
          让循环
          <br />
          可见。
        </h2>
        <p className="empty-desc">
          对话、工具调用、审批与上下文压缩发生在同一张工作台上。每一步都有迹可循，每条结果都能回到历史。
        </p>
        <div className="empty-starters">
          <div className="empty-starters-label">
            <span />
            从这些开始
          </div>
          {starters.map((starter) => {
            const Icon = starter.icon;
            return (
              <button className="starter" key={starter.title} onClick={() => onPick(starter.title)}>
                <Icon size={14} className="accent-icon" />
                <span>{starter.title}</span>
                <span className="starter-tag mono">{starter.tag}</span>
                <ArrowUpRight size={14} className="starter-arrow" />
              </button>
            );
          })}
        </div>
      </div>
      <div className="empty-orbit">
        <OrbitDiagram />
      </div>
    </div>
  );
}
