import { useEffect, useState } from "react";
import { ChartColumn, RefreshCw } from "lucide-react";
import { api } from "../api";
import type { ProjectUsage, SessionUsage } from "../types";

interface UsagePanelProps {
  /** 当前项目 id：用量是按项目聚合的，切项目要重新拉 */
  projectId?: string | null;
  /** 当前会话 id：列表里高亮它，并单独拉一份明细 */
  sessionId?: string | null;
}

function formatNumber(value: number | undefined | null): string {
  if (typeof value !== "number" || !Number.isFinite(value)) return "—";
  return Math.round(value).toLocaleString("en-US");
}

/**
 * 用量面板：项目级汇总 + 按会话拆开。
 * <p>
 * 数据来自 `GET /api/usage`（项目总量 + 每个会话一行），当前会话再单独拉
 * `GET /api/sessions/{id}/usage` 拿模型名和消息数——列表接口里没有 model。
 */
export function UsagePanel({ projectId, sessionId }: UsagePanelProps) {
  const [usage, setUsage] = useState<ProjectUsage | null>(null);
  const [detail, setDetail] = useState<SessionUsage | null>(null);
  const [loading, setLoading] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // 当前会话明细单独一个错误位：它挂了不该把项目汇总一起判为失败
  const [detailError, setDetailError] = useState<string | null>(null);
  // 手动刷新时加一，让会话明细跟着重拉
  const [reloadToken, setReloadToken] = useState(0);

  useEffect(() => {
    let alive = true;
    setLoading(true);
    setError(null);
    api
      .usage()
      .then((next) => {
        if (alive) setUsage(next);
      })
      .catch((cause: unknown) => {
        if (alive) setError(cause instanceof Error ? cause.message : "无法读取用量");
      })
      .finally(() => {
        if (alive) setLoading(false);
      });
    return () => {
      alive = false;
    };
  }, [projectId, reloadToken]);

  // 当前会话明细：切会话或手动刷新时重拉
  useEffect(() => {
    if (!sessionId) {
      setDetail(null);
      setDetailError(null);
      return;
    }
    let alive = true;
    setDetailError(null);
    api
      .sessionUsage(sessionId)
      .then((next) => {
        if (alive) setDetail(next);
      })
      .catch((cause: unknown) => {
        if (!alive) return;
        setDetail(null);
        setDetailError(cause instanceof Error ? cause.message : "无法读取当前会话用量");
      });
    return () => {
      alive = false;
    };
  }, [sessionId, reloadToken]);

  async function refresh() {
    if (refreshing) return;
    setRefreshing(true);
    setError(null);
    try {
      // 直接拉一次项目用量，顺便让会话明细跟着重拉
      setUsage(await api.usage());
      setReloadToken((token) => token + 1);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "刷新用量失败");
    } finally {
      setRefreshing(false);
    }
  }

  const busy = loading || refreshing;
  const totals = usage?.totals;
  const sessions = usage?.sessions ?? [];
  const topTotal = sessions.reduce((max, item) => Math.max(max, item.totalTokens), 0);

  return (
    <div className="panel-tab">
      <div className="panel-tab-head">
        <div className="panel-tab-title">
          <ChartColumn size={13} className="accent-icon" />
          <span>项目用量</span>
        </div>
        <button
          className="button ghost panel-action"
          disabled={busy}
          onClick={() => void refresh()}
          title="重新汇总用量"
        >
          <RefreshCw size={12} className={refreshing ? "is-spinning" : undefined} />
          {refreshing ? "刷新中…" : "刷新"}
        </button>
      </div>

      <div className="panel-path mono">{usage?.model || "—"}</div>

      {error ? <div className="panel-error">{error}</div> : null}

      {loading && !usage ? (
        <div className="panel-empty">正在汇总用量…</div>
      ) : (
        <>
          <div className="usage-totals">
            <div className="usage-total">
              <span className="usage-total-label">总 tokens</span>
              <strong className="mono">{formatNumber(totals?.totalTokens)}</strong>
            </div>
            <div className="usage-total">
              <span className="usage-total-label">输入</span>
              <strong className="mono">{formatNumber(totals?.promptTokens)}</strong>
            </div>
            <div className="usage-total">
              <span className="usage-total-label">输出</span>
              <strong className="mono">{formatNumber(totals?.completionTokens)}</strong>
            </div>
            <div className="usage-total">
              <span className="usage-total-label">缓存命中</span>
              <strong className="mono">{formatNumber(totals?.cachedTokens)}</strong>
            </div>
          </div>

          {detail ? (
            <div className="usage-detail">
              <div className="usage-detail-head">
                <span>当前会话</span>
                <span className="mono">{detail.model || "—"}</span>
              </div>
              <div className="usage-detail-title">{detail.title || "未命名会话"}</div>
              <div className="usage-detail-meta mono">
                {formatNumber(detail.totalTokens)} tokens · 入{" "}
                {formatNumber(detail.promptTokens)} / 出 {formatNumber(detail.completionTokens)} ·{" "}
                {formatNumber(detail.messageCount)} 条消息
              </div>
            </div>
          ) : detailError ? (
            <div className="panel-error">{detailError}</div>
          ) : null}

          <div className="panel-tab-head panel-tab-head-sub">
            <span className="panel-count mono">{sessions.length} sessions</span>
          </div>

          {sessions.length === 0 ? (
            <div className="panel-empty">这个项目还没有产生用量。发一条消息后再看。</div>
          ) : (
            <div className="usage-list">
              {sessions.map((item) => {
                const isActive = sessionId === item.id;
                const ratio = topTotal > 0 ? Math.max(2, (item.totalTokens / topTotal) * 100) : 0;
                return (
                  <div className={`usage-row ${isActive ? "is-active" : ""}`} key={item.id}>
                    <div className="usage-row-head">
                      <span className="usage-row-title" title={item.title || item.id}>
                        {item.title || "未命名会话"}
                      </span>
                      <span className="usage-row-tokens mono">
                        {formatNumber(item.totalTokens)}
                      </span>
                    </div>
                    <div className="usage-row-bar">
                      <span style={{ width: `${ratio}%` }} />
                    </div>
                    <div className="usage-row-meta mono">
                      入 {formatNumber(item.promptTokens)} / 出{" "}
                      {formatNumber(item.completionTokens)}
                      {item.cachedTokens > 0 ? ` · 缓存 ${formatNumber(item.cachedTokens)}` : ""}
                      {` · ${formatNumber(item.messageCount)} 条`}
                    </div>
                    <div className="usage-row-id mono">{item.id}</div>
                  </div>
                );
              })}
            </div>
          )}
        </>
      )}
    </div>
  );
}
