const nodes = [
	{ icon: "icon-[lucide--brain]", label: "模型", note: "思考", x: "50%", y: "3%" },
	{ icon: "icon-[lucide--terminal]", label: "工具", note: "执行", x: "97%", y: "50%" },
	{ icon: "icon-[lucide--corner-down-left]", label: "回填", note: "历史", x: "50%", y: "97%" },
	{ icon: "icon-[lucide--refresh-cw]", label: "继续", note: "循环", x: "3%", y: "50%" },
];

export function OrbitDiagram() {
	return (
		<div className="relative size-[360px]">
			<div className="absolute inset-0 rounded-full border border-line" />
			<div className="absolute inset-[26px] animate-orbit rounded-full border border-dashed border-primary/30" />
			<div className="absolute inset-[72px] rounded-full border border-line/80" />
			<div className="absolute inset-[116px] rounded-full bg-[radial-gradient(circle,rgba(37,87,255,0.16),transparent_68%)]" />

			<div className="absolute left-1/2 top-1/2 flex size-[132px] -translate-x-1/2 -translate-y-1/2 flex-col items-center justify-center rounded-full bg-raised/80 shadow-[0_20px_60px_rgba(37,87,255,0.14)] backdrop-blur-md">
				<span className="font-display text-[38px] font-semibold leading-none tracking-tight text-surface-foreground">LOOP</span>
				<span className="mt-1.5 font-mono text-[11px] text-primary">4 STEPS · LIVE</span>
			</div>

			{nodes.map((node) => (
				<div
					key={node.label}
					className="absolute flex -translate-x-1/2 -translate-y-1/2 flex-col items-center"
					style={{ left: node.x, top: node.y }}
				>
					<div className="flex size-[48px] items-center justify-center text-primary">
						<span className={`${node.icon} size-6`} />
					</div>
					<div className="mt-1.5 text-[12px] text-surface-foreground">{node.label}</div>
					<div className="mt-0.5 font-mono text-[11px] text-faint">{node.note}</div>
				</div>
			))}

			<span className="absolute left-1/2 top-[52%] size-1.5 -translate-x-1/2 rounded-full bg-primary shadow-[0_0_18px_rgba(37,87,255,0.65)]" />
		</div>
	);
}
