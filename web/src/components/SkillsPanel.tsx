import { useEffect, useState } from "react";
import { FolderOpen, Globe2, RefreshCw, Sparkles } from "lucide-react";
import { api } from "../api";
import type { SkillsResponse } from "../types";

interface SkillsPanelProps {
  /** 当前项目 id：切项目后要重新扫描 */
  projectId?: string | null;
}

/**
 * 技能面板：列出当前可用的技能。
 * <p>
 * 技能分两层：全局 {@code ~/.pureharness/skills}（所有项目共享）
 * 和项目 {@code <project>/skills}（只属于这个项目）。同名时项目覆盖全局，
 * 所以这里显示的就是模型真正看到的那一份。
 * <p>
 * 只展示 L1 清单（name / description / triggers）——正文属于 L2，
 * 面板不该替模型提前加载。
 */
export function SkillsPanel({ projectId }: SkillsPanelProps) {
  const [data, setData] = useState<SkillsResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [reloading, setReloading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // 挂载时拉一次；projectId 变了（切项目）再拉一次
  useEffect(() => {
    let alive = true;
    setLoading(true);
    setError(null);
    api
      .skills()
      .then((next) => {
        if (alive) setData(next);
      })
      .catch((cause: unknown) => {
        if (alive) setError(cause instanceof Error ? cause.message : "无法读取技能列表");
      })
      .finally(() => {
        if (alive) setLoading(false);
      });
    return () => {
      alive = false;
    };
  }, [projectId]);

  async function reload() {
    if (reloading) return;
    setReloading(true);
    setError(null);
    try {
      setData(await api.reloadSkills());
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "重新加载技能失败");
    } finally {
      setReloading(false);
    }
  }

  const busy = loading || reloading;
  const skills = data?.skills ?? [];
  const roots = data?.roots && data.roots.length > 0 ? data.roots : (data?.rootPath ? [data.rootPath] : []);
  const globalCount = skills.filter((skill) => skill.scope === "global").length;
  const projectCount = skills.length - globalCount;

  return (
    <div className="panel-tab">
      <div className="panel-tab-head">
        <div className="panel-tab-title">
          <FolderOpen size={13} className="accent-icon" />
          <span>技能目录</span>
        </div>
        <button
          className="button ghost panel-action"
          disabled={busy}
          onClick={() => void reload()}
          title="重新扫描全局和项目技能目录"
        >
          <RefreshCw size={12} className={reloading ? "is-spinning" : undefined} />
          {reloading ? "重载中…" : "重新加载"}
        </button>
      </div>

      <div className="panel-roots">
        {roots.length === 0 ? (
          <div className="panel-path mono">—</div>
        ) : (
          roots.map((root, index) => (
            <div className="panel-root-row" key={root}>
              {index === 0 && roots.length > 1 ? (
                <Globe2 size={11} className="panel-root-icon" aria-hidden="true" />
              ) : (
                <FolderOpen size={11} className="panel-root-icon" aria-hidden="true" />
              )}
              <span className="panel-path mono" title={root}>{root}</span>
              <span className="panel-root-tag mono">
                {index === 0 && roots.length > 1 ? "全局" : "项目"}
              </span>
            </div>
          ))
        )}
      </div>

      {error ? <div className="panel-error">{error}</div> : null}

      <div className="panel-tab-head panel-tab-head-sub">
        <div className="panel-tab-title">
          <Sparkles size={13} className="accent-icon" />
          <span>技能</span>
        </div>
        <span className="panel-count mono">
          {loading
            ? "加载中…"
            : `${skills.length} skills${globalCount > 0 ? ` · 全局 ${globalCount}` : ""}${
                projectCount > 0 ? ` · 项目 ${projectCount}` : ""
              }`}
        </span>
      </div>

      {loading && !data ? (
        <div className="panel-empty">正在扫描技能目录…</div>
      ) : skills.length === 0 ? (
        <div className="panel-empty">
          还没有可用技能。全局技能放{" "}
          <span className="mono">~/.pureharness/skills/&lt;name&gt;/SKILL.md</span>，
          项目技能放 <span className="mono">&lt;project&gt;/skills/&lt;name&gt;/SKILL.md</span>，
          保存后点「重新加载」即可生效。
        </div>
      ) : (
        <div className="skill-list">
          {skills.map((skill) => (
            <div className="skill-card" key={skill.name}>
              <div className="skill-card-head">
                <span className="skill-name mono">{skill.name}</span>
                {skill.scope ? (
                  <span className={`skill-scope mono is-${skill.scope}`}>
                    {skill.scope === "global" ? "全局" : "项目"}
                  </span>
                ) : null}
                {skill.triggers.length > 0 ? (
                  <span className="panel-count mono">{skill.triggers.length} triggers</span>
                ) : null}
              </div>
              {skill.description ? (
                <p className="skill-desc">{skill.description}</p>
              ) : (
                <p className="skill-desc faint">没有描述</p>
              )}
              {skill.triggers.length > 0 ? (
                <div className="skill-triggers">
                  {skill.triggers.map((trigger) => (
                    <span key={trigger}>{trigger}</span>
                  ))}
                </div>
              ) : null}
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
