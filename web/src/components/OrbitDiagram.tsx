import { Brain, CornerDownLeft, RefreshCw, Terminal } from "lucide-react";

const nodes = [
  { icon: Brain, label: "模型", note: "思考", x: "50%", y: "2%" },
  { icon: Terminal, label: "工具", note: "执行", x: "98%", y: "50%" },
  { icon: CornerDownLeft, label: "回填", note: "历史", x: "50%", y: "98%" },
  { icon: RefreshCw, label: "继续", note: "循环", x: "2%", y: "50%" },
];

export function OrbitDiagram() {
  return (
    <div className="orbit" aria-label="AgentLoop 四步示意">
      <div className="orbit-ring orbit-ring-outer" />
      <div className="orbit-ring orbit-ring-dashed" />
      <div className="orbit-ring orbit-ring-inner" />
      <div className="orbit-glow" />
      <div className="orbit-core">
        <strong>LOOP</strong>
        <span className="mono">4 STEPS · LIVE</span>
      </div>
      {nodes.map((node) => {
        const Icon = node.icon;
        return (
          <div className="orbit-node" style={{ left: node.x, top: node.y }} key={node.label}>
            <Icon size={22} className="orbit-icon" />
            <span className="orbit-label">{node.label}</span>
            <span className="orbit-note mono">{node.note}</span>
          </div>
        );
      })}
      <span className="orbit-pulse" />
    </div>
  );
}
