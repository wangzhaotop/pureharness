import { useEffect, useState } from "react";
import { FolderOpen, Globe2, PlugZap, RefreshCw } from "lucide-react";
import { api } from "../api";
import type { McpStatus } from "../types";

interface McpPanelProps {
  /** 当前项目 id：MCP 是按项目根目录配的，切项目要重新拉 */
  projectId?: string | null;
  /** App 已经有一份 MCP 状态，先拿它渲染，避免打开 tab 时闪一下空列表 */
  initial?: McpStatus | null;
  /** 重新加载成功后同步给 App，信号面板跟着更新 */
  onStatusChange?: (status: McpStatus) => void;
}

/**
 * MCP 管理面板：把 `GET /api/mcp` 的状态摊开，并提供「重新连接」。
 * <p>
 * 重连走 `POST /api/mcp/reload`，服务端会重读 mcp.json 并重建连接，
 * 所以这里拿到的是重连之后的新状态，不用再单独拉一次。
 */
export function McpPanel({ projectId, initial = null, onStatusChange }: McpPanelProps) {
  const [status, setStatus] = useState<McpStatus | null>(initial);
  const [loading, setLoading] = useState(false);
  const [reloading, setReloading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    setLoading(true);
    setError(null);
    api
      .mcp()
      .then((next) => {
        if (!alive) return;
        setStatus(next);
        onStatusChange?.(next);
      })
      .catch((cause: unknown) => {
        if (alive) setError(cause instanceof Error ? cause.message : "无法读取 MCP 状态");
      })
      .finally(() => {
        if (alive) setLoading(false);
      });
    return () => {
      alive = false;
    };
    // onStatusChange 每次渲染都是新函数，放进依赖会无限重拉，所以只跟项目走
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [projectId]);

  // App 的 15 秒轮询会刷新 mcpStatus，面板跟着走，不用自己再挂定时器
  useEffect(() => {
    if (initial) setStatus(initial);
  }, [initial]);

  async function reload() {
    if (reloading) return;
    setReloading(true);
    setError(null);
    try {
      const next = await api.reloadMcp();
      setStatus(next);
      onStatusChange?.(next);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "重新连接 MCP 失败");
    } finally {
      setReloading(false);
    }
  }

  const busy = loading || reloading;
  const servers = status?.servers ?? [];
  const connectedCount = servers.filter((server) => server.connected).length;

  return (
    <div className="panel-tab">
      <div className="panel-tab-head">
        <div className="panel-tab-title">
          <PlugZap size={13} className="accent-icon" />
          <span>MCP 服务器</span>
        </div>
        <button
          className="button ghost panel-action"
          disabled={busy}
          onClick={() => void reload()}
          title="重读 mcp.json 并重建连接"
        >
          <RefreshCw size={12} className={reloading ? "is-spinning" : undefined} />
          {reloading ? "重连中…" : "重新连接"}
        </button>
      </div>

      <div className="panel-roots">
        {(status?.configPaths && status.configPaths.length > 0
          ? status.configPaths
          : status?.configPath
            ? [status.configPath]
            : []
        ).map((path, index, list) => (
          <div className="panel-root-row" key={path}>
            {index === 0 && list.length > 1 ? (
              <Globe2 size={11} className="panel-root-icon" aria-hidden="true" />
            ) : (
              <FolderOpen size={11} className="panel-root-icon" aria-hidden="true" />
            )}
            <span className="panel-path mono" title={path}>{path}</span>
            <span className="panel-root-tag mono">
              {index === 0 && list.length > 1 ? "全局" : "项目"}
            </span>
          </div>
        ))}
        {!status?.configPath && (!status?.configPaths || status.configPaths.length === 0) ? (
          <div className="panel-path mono">—</div>
        ) : null}
      </div>

      {error ? <div className="panel-error">{error}</div> : null}

      <div className="panel-tab-head panel-tab-head-sub">
        <span className="panel-count mono">
          {loading && !status
            ? "加载中…"
            : `${connectedCount}/${servers.length} 已连接 · ${status?.notificationCount ?? 0} 条通知`}
        </span>
      </div>

      {loading && !status ? (
        <div className="panel-empty">正在读取 MCP 状态…</div>
      ) : !status || !status.configured ? (
        <div className="panel-empty">
          未配置 MCP。放一个 <span className="mono">mcp.json</span> 再点「重新连接」：
          全局放 <span className="mono">~/.pureharness/mcp.json</span>（所有项目共享），
          或项目根目录放一个（覆盖全局同名 server）。
        </div>
      ) : servers.length === 0 ? (
        <div className="panel-empty">mcp.json 里没有启用的 server。</div>
      ) : (
        <div className="mcp-list">
          {servers.map((server) => (
            <div className="mcp-card" key={server.name}>
              <div className="mcp-card-head">
                <span className={`status-dot ${server.connected ? "is-live" : ""}`} />
                <span className="mcp-card-name">{server.name}</span>
                {server.scope ? (
                  <span className={`mcp-scope mono is-${server.scope}`}>
                    {server.scope === "global" ? "全局" : "项目"}
                  </span>
                ) : null}
                <span className="panel-count mono">
                  {server.transport}
                  {server.oauth ? " · oauth" : ""}
                  {server.sampling ? " · sampling" : ""}
                  {server.toolLoading === "lazy" ? " · lazy" : ""}
                </span>
              </div>

              {server.connected ? (
                <>
                  <div className="mcp-card-meta mono">
                    {server.tools.length} tools · {server.resources} resources ·{" "}
                    {server.prompts} prompts
                  </div>
                  {server.tools.length > 0 ? (
                    <div className="mcp-tools">
                      {server.tools.slice(0, 8).map((tool) => (
                        <span key={tool}>{tool}</span>
                      ))}
                      {server.tools.length > 8 ? (
                        <span className="more">+{server.tools.length - 8}</span>
                      ) : null}
                    </div>
                  ) : null}
                </>
              ) : (
                <div className="mcp-card-error">{server.error || "未连接"}</div>
              )}
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
