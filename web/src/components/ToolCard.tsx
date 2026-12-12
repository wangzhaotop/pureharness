import { useEffect, useState } from "react";
import { Check, ChevronDown, ChevronRight, LoaderCircle, X } from "lucide-react";
import type { ToolRun } from "../types";
import { formatDuration } from "../lib";
import { ToolIcon } from "./ToolIcon";

export function ToolCard({ tool }: { tool: ToolRun }) {
  const [open, setOpen] = useState(tool.status === "error");
  useEffect(() => {
    if (tool.status === "error") setOpen(true);
  }, [tool.status]);
  const duration = tool.finishedAt && tool.startedAt ? tool.finishedAt - tool.startedAt : 0;
  return (
    <div className={`tool-card status-${tool.status}`}>
      {tool.status === "running" ? (
        <div className="tool-scan">
          <span />
        </div>
      ) : null}
      <button className="tool-head" onClick={() => setOpen((value) => !value)}>
        <ToolIcon name={tool.name} size={14} />
        <span className="tool-name">{tool.name}</span>
        <span className="tool-args">{tool.args}</span>
        <span className="tool-status">
          {tool.status === "running" ? (
            <>
              <LoaderCircle size={12} className="spin" />
              <span>运行中</span>
            </>
          ) : tool.status === "error" ? (
            <>
              <X size={12} />
              <span>失败</span>
            </>
          ) : (
            <>
              <Check size={12} />
              <span className="mono">{formatDuration(duration)}</span>
            </>
          )}
        </span>
        {open ? <ChevronDown size={13} /> : <ChevronRight size={13} />}
      </button>
      {open ? (
        <div className="tool-body">
          {tool.result ? (
            <pre>{tool.result}</pre>
          ) : tool.status === "running" ? (
            <div className="tool-running-line">
              <span className="pulse-dot" />
              正在执行…
            </div>
          ) : (
            <span className="muted">没有输出</span>
          )}
        </div>
      ) : null}
    </div>
  );
}
