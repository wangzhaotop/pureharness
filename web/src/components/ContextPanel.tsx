import type { ContextPart, ContextReport } from "../types";

interface Tile {
  key: string;
  label: string;
  tokens: number;
  x: number;
  y: number;
  w: number;
  h: number;
}

function short(value: number): string {
  if (value >= 1_000_000) return `${(value / 1_000_000).toFixed(1)}M`;
  if (value >= 1_000) return `${(value / 1_000).toFixed(1)}K`;
  return String(value);
}

function number(value: number): string {
  return Math.round(value).toLocaleString("en-US");
}

/**
 * 简易 slice-and-dice treemap：先按 token 降序，再交替横/竖切。
 * 不求数学最优，只求在小面板里能看清每一类的占比。
 */
function layout(parts: ContextPart[]): Tile[] {
  const total = parts.reduce((sum, part) => sum + part.tokens, 0);
  if (total <= 0) return [];
  const sorted = [...parts].sort((a, b) => b.tokens - a.tokens);
  const tiles: Tile[] = [];
  let x = 0;
  let y = 0;
  let w = 100;
  let h = 100;
  let remaining = total;

  sorted.forEach((part, index) => {
    const ratio = remaining > 0 ? part.tokens / remaining : 0;
    if (part.tokens <= 0) return;
    if (index % 2 === 0) {
      const width = Math.max(0, w * ratio);
      tiles.push({ key: part.key, label: part.label, tokens: part.tokens, x, y, w: width, h });
      x += width;
      w -= width;
    } else {
      const height = Math.max(0, h * ratio);
      tiles.push({ key: part.key, label: part.label, tokens: part.tokens, x, y, w, h: height });
      y += height;
      h -= height;
    }
    remaining -= part.tokens;
  });
  return tiles;
}

export function ContextPanel({ context }: { context: ContextReport | null }) {
  if (!context) {
    return (
      <div className="context-panel">
        <div className="context-head">
          <span>上下文拆解</span>
          <span className="mono">--</span>
        </div>
        <div className="context-empty">还没有上下文数据。发一条消息后刷新。</div>
      </div>
    );
  }

  const usedWidth = context.usedTokens <= 0
    ? 0
    : Math.min(100, Math.max(34, context.usedPercent));
  const tiles = layout(context.parts);
  const rounds = context.rounds.slice(-6);
  const tools = [...context.tools]
    .sort((a, b) =>
      b.resultTokens + b.argumentTokens + b.schemaTokens
      - (a.resultTokens + a.argumentTokens + a.schemaTokens))
    .slice(0, 4);

  return (
    <div className="context-panel">
      <div className="context-head">
        <span>上下文拆解</span>
        <span className="mono">
          {short(context.usedTokens)} / {short(context.windowTokens)}
        </span>
      </div>

      {context.usedTokens <= 0 ? (
        <div className="context-empty">当前还没有消息。</div>
      ) : (
        <>
          <div className="context-treemap" title={`实际已用 ${context.usedPercent.toFixed(1)}%`}>
            <div className="context-used" style={{ width: `${usedWidth}%` }}>
              {tiles.map((tile) => (
                <div
                  key={tile.key}
                  className={`ctx-tile ctx-${tile.key}`}
                  style={{
                    left: `${tile.x}%`,
                    top: `${tile.y}%`,
                    width: `${tile.w}%`,
                    height: `${tile.h}%`,
                  }}
                  title={`${tile.label} · ${number(tile.tokens)} token`}
                >
                  {tile.w > 12 && tile.h > 22 ? (
                    <>
                      <strong>{tile.label}</strong>
                      <span>{short(tile.tokens)}</span>
                    </>
                  ) : null}
                </div>
              ))}
            </div>
            {usedWidth < 100 ? (
              <div className="context-remaining" style={{ width: `${100 - usedWidth}%` }}>
                <span>剩余</span>
                <strong>{short(context.remainingTokens)}</strong>
                <small>{context.windowTokens > 0
                  ? `${(100 - context.usedPercent).toFixed(1)}%`
                  : "窗口未配置"}</small>
              </div>
            ) : null}
          </div>

          <div className="context-legend">
            {context.parts.map((part) => (
              <span key={part.key}>
                <i className={`ctx-dot ctx-${part.key}`} />
                {part.label}
                <em className="mono">{short(part.tokens)}</em>
              </span>
            ))}
          </div>

          <div className="context-meta">
            <span>
              已用 <b>{context.usedPercent.toFixed(1)}%</b>
              <span className="muted"> · 约还能容纳 {number(context.estimatedRequestsLeft)} 个请求</span>
            </span>
            <span>
              缓存{" "}
              <b>{context.cacheReported ? `${context.cacheHitRate.toFixed(1)}%` : "未上报"}</b>
              {context.cacheReported ? (
                <span className="muted">
                  {" "}· {short(context.cachedTokens)} 命中 / {short(context.newTokens)} 新增
                </span>
              ) : null}
            </span>
            <span>
              压缩阈值 <b>{short(context.compactThreshold)}</b>
              <span className="muted"> · {context.compactThreshold > 0
                ? `${((context.usedTokens / context.compactThreshold) * 100).toFixed(0)}%`
                : "--"}</span>
            </span>
          </div>

          {rounds.length > 0 ? (
            <div className="context-detail">
              <span className="context-detail-label">轮次</span>
              <div className="context-chips">
                {rounds.map((round) => (
                  <span key={round.round} title={`${round.messages} 条消息`}>
                    第 {round.round} 轮 <em className="mono">{short(round.tokens)}</em>
                  </span>
                ))}
              </div>
            </div>
          ) : null}

          {tools.length > 0 ? (
            <div className="context-detail">
              <span className="context-detail-label">工具</span>
              <div className="context-chips">
                {tools.map((tool) => (
                  <span key={tool.name} title={`schema ${number(tool.schemaTokens)} · 结果 ${number(tool.resultTokens)} · 参数 ${number(tool.argumentTokens)}`}>
                    {tool.name} <em className="mono">{short(tool.schemaTokens + tool.resultTokens + tool.argumentTokens)}</em>
                  </span>
                ))}
              </div>
            </div>
          ) : null}
        </>
      )}
    </div>
  );
}
