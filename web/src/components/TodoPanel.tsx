import { CheckCircle2, Circle, ListTodo, Loader2 } from "lucide-react";
import type { TodoItem, TodoStatus } from "../types";

interface TodoPanelProps {
  todos: TodoItem[];
  /** 首次拉取中，还没有任何数据 */
  loading?: boolean;
  /** 就地显示错误，不落全局错误条 */
  error?: string | null;
}

const SEGMENTS: Array<{ status: TodoStatus; label: string }> = [
  { status: "pending", label: "待办" },
  { status: "in_progress", label: "进行中" },
  { status: "done", label: "已完成" },
];

function StatusIcon({ status }: { status: TodoStatus }) {
  if (status === "done") return <CheckCircle2 size={11} className="todo-icon is-done" />;
  if (status === "in_progress") return <Loader2 size={11} className="todo-icon is-live" />;
  return <Circle size={11} className="todo-icon" />;
}

/**
 * 计划 / TODO 面板，挂在信号面板状态区下方。
 * <p>
 * 数据由 App 轮询 `GET /api/sessions/{id}/todos` 后传进来——面板自己不拉，
 * 免得会话切换时出现两个数据源打架。三段（进行中 / 待办 / 已完成）
 * 分开显示，各带计数，顺序上先看正在做的。
 */
export function TodoPanel({ todos, loading = false, error = null }: TodoPanelProps) {
  const groups = SEGMENTS.map((segment) => ({
    ...segment,
    items: todos.filter((todo) => todo.status === segment.status),
  }));
  const done = todos.filter((todo) => todo.status === "done").length;
  const percent = todos.length > 0 ? Math.round((done / todos.length) * 100) : 0;

  return (
    <div className="todo-panel">
      <div className="signal-events-head">
        <span>计划</span>
        <span className="mono">
          {todos.length > 0 ? `${done}/${todos.length} 完成` : "0 steps"}
        </span>
      </div>

      {error ? <div className="panel-error">{error}</div> : null}

      {loading && todos.length === 0 ? (
        <div className="todo-empty">正在读取计划…</div>
      ) : todos.length === 0 ? (
        <div className="todo-empty">
          <ListTodo size={14} />
          <span>暂无计划</span>
        </div>
      ) : (
        <>
          <div className="todo-progress">
            <span style={{ width: `${percent}%` }} />
          </div>
          {groups.map((group) =>
            group.items.length === 0 ? null : (
              <div className={`todo-group is-${group.status}`} key={group.status}>
                <div className="todo-group-head">
                  <span>{group.label}</span>
                  <span className="mono">{group.items.length}</span>
                </div>
                {group.items.map((todo) => (
                  <div className={`todo-item is-${todo.status}`} key={todo.id}>
                    <StatusIcon status={todo.status} />
                    <span className="todo-text">{todo.text}</span>
                  </div>
                ))}
              </div>
            ),
          )}
        </>
      )}
    </div>
  );
}
