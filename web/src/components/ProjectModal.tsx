import { useEffect, useRef, useState } from "react";
import { FolderPlus, X } from "lucide-react";

interface ProjectModalProps {
  open: boolean;
  onClose: () => void;
  /** 抛错交给弹窗自己显示，不要落到全局错误条 */
  onCreate: (name: string, rootPath: string) => Promise<void>;
}

export function ProjectModal({ open, onClose, onCreate }: ProjectModalProps) {
  const [name, setName] = useState("");
  const [rootPath, setRootPath] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const nameRef = useRef<HTMLInputElement>(null);
  // onClose 每次渲染都是新函数，用 ref 拿最新的，避免 effect 反复重跑把输入清掉
  const closeRef = useRef(onClose);
  // Esc 的监听只挂一次，读 ref 才能知道此刻是不是正在提交
  const busyRef = useRef(false);

  useEffect(() => {
    closeRef.current = onClose;
  }, [onClose]);

  useEffect(() => {
    busyRef.current = busy;
  }, [busy]);

  useEffect(() => {
    if (!open) return;
    setName("");
    setRootPath("");
    setError(null);
    setBusy(false);
    const focusTimer = window.setTimeout(() => nameRef.current?.focus(), 0);
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        event.stopPropagation();
        if (!busyRef.current) closeRef.current();
      }
    };
    document.addEventListener("keydown", onKeyDown);
    return () => {
      window.clearTimeout(focusTimer);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [open]);

  if (!open) return null;

  const canSubmit = name.trim().length > 0 && rootPath.trim().length > 0 && !busy;

  // 提交中不允许关窗：请求已经发出去了，这时候关掉只会让人以为没建成
  function requestClose() {
    if (busy) return;
    onClose();
  }

  async function submit() {
    if (busy) return;
    const trimmedName = name.trim();
    const trimmedRoot = rootPath.trim();
    // 两个都必填：名字给列表看，根目录决定会话/工具的边界
    if (!trimmedName) {
      setError("项目名称必填");
      nameRef.current?.focus();
      return;
    }
    if (!trimmedRoot) {
      setError("根目录路径必填");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await onCreate(trimmedName, trimmedRoot);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法创建项目");
      setBusy(false);
    }
  }

  return (
    <div
      className="settings-overlay"
      // 用 mousedown 起点判断：在面板里按下、拖到遮罩上松手不该关窗
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) requestClose();
      }}
    >
      <div
        className="settings-modal project-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="project-modal-title"
        tabIndex={-1}
      >
        <div className="settings-head">
          <div className="settings-head-text">
            <h2 id="project-modal-title">新建项目</h2>
            <p>每个项目有独立的根目录，会话、技能和 MCP 配置都跟着它走。</p>
          </div>
          <button className="icon-button" aria-label="关闭新建项目" onClick={requestClose}>
            <X size={16} />
          </button>
        </div>

        <div className="settings-body">
          {error ? <div className="settings-error">{error}</div> : null}

          <div className="project-form">
            <label className="project-field">
              <span className="project-field-label">项目名称</span>
              <input
                ref={nameRef}
                className="project-input"
                value={name}
                placeholder="例如 pureharness"
                maxLength={64}
                disabled={busy}
                onChange={(event) => setName(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === "Enter") {
                    event.preventDefault();
                    void submit();
                  }
                }}
              />
            </label>

            <label className="project-field">
              <span className="project-field-label">根目录路径</span>
              <input
                className="project-input mono"
                value={rootPath}
                placeholder="/Users/you/projects/my-app"
                spellCheck={false}
                autoCapitalize="off"
                autoCorrect="off"
                disabled={busy}
                onChange={(event) => setRootPath(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === "Enter") {
                    event.preventDefault();
                    void submit();
                  }
                }}
              />
              <span className="project-field-hint">
                绝对路径。目录不存在时由服务端创建。
              </span>
            </label>
          </div>
        </div>

        <div className="settings-foot">
          <span className="settings-foot-hint">Esc 或点击遮罩关闭</span>
          <div className="project-foot-actions">
            <button className="button ghost" onClick={requestClose} disabled={busy}>
              取消
            </button>
            <button className="button primary" disabled={!canSubmit} onClick={() => void submit()}>
              <FolderPlus size={13} className="project-foot-icon" />
              {busy ? "创建中…" : "创建并打开"}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
