import { useEffect, useState } from "react";
import { NotebookText, RefreshCw } from "lucide-react";
import { api } from "../api";
import type { MemoryFile } from "../types";

interface MemoryPanelProps {
  /** 当前项目 id：AGENTS.md 按项目根目录放，切项目要重新拉 */
  projectId?: string | null;
}

/** updatedAt 是毫秒时间戳；0 / 缺失时显示占位，不要渲染成 1970 */
function formatUpdatedAt(value: number): string {
  if (!Number.isFinite(value) || value <= 0) return "—";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "—";
  return date.toLocaleString("zh-CN", {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  });
}

/**
 * 记忆面板：展示项目根目录的 AGENTS.md（项目级记忆）。
 * <p>
 * 只读——记忆文件是用户手写的上下文，面板负责让人看清
 * 「有没有、在哪、什么时候改的、写了什么」，改内容还是去编辑器。
 */
export function MemoryPanel({ projectId }: MemoryPanelProps) {
  const [memory, setMemory] = useState<MemoryFile | null>(null);
  const [loading, setLoading] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    setLoading(true);
    setError(null);
    api
      .memory()
      .then((next) => {
        if (alive) setMemory(next);
      })
      .catch((cause: unknown) => {
        if (alive) setError(cause instanceof Error ? cause.message : "无法读取记忆文件");
      })
      .finally(() => {
        if (alive) setLoading(false);
      });
    return () => {
      alive = false;
    };
  }, [projectId]);

  async function refresh() {
    if (refreshing) return;
    setRefreshing(true);
    setError(null);
    try {
      setMemory(await api.memory());
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "刷新记忆文件失败");
    } finally {
      setRefreshing(false);
    }
  }

  const busy = loading || refreshing;

  return (
    <div className="panel-tab">
      <div className="panel-tab-head">
        <div className="panel-tab-title">
          <NotebookText size={13} className="accent-icon" />
          <span>项目记忆</span>
        </div>
        <button
          className="button ghost panel-action"
          disabled={busy}
          onClick={() => void refresh()}
          title="重新读取 AGENTS.md"
        >
          <RefreshCw size={12} className={refreshing ? "is-spinning" : undefined} />
          {refreshing ? "刷新中…" : "刷新"}
        </button>
      </div>

      <div className="panel-path mono">{memory?.path || "—"}</div>

      {error ? <div className="panel-error">{error}</div> : null}

      <div className="panel-tab-head panel-tab-head-sub">
        <span className="panel-count mono">
          {loading && !memory
            ? "加载中…"
            : memory?.exists
              ? `已加载 · 更新于 ${formatUpdatedAt(memory.updatedAt)}`
              : "未找到记忆文件"}
        </span>
      </div>

      {loading && !memory ? (
        <div className="panel-empty">正在读取 AGENTS.md…</div>
      ) : !memory?.exists ? (
        <div className="panel-empty">
          这个项目还没有记忆文件。在项目根目录新建{" "}
          <span className="mono">AGENTS.md</span>，写下项目约定、命令和禁区，
          下次请求就会带上它。
        </div>
      ) : memory.content.trim() ? (
        <pre className="memory-content mono">{memory.content}</pre>
      ) : (
        <div className="panel-empty">AGENTS.md 是空文件。</div>
      )}
    </div>
  );
}
