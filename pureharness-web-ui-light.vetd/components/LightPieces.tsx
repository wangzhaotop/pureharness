import type { ReactNode } from "react";

export function LightUserMessage({ children, time }: { children: ReactNode; time: string }) {
	return (
		<div className="flex justify-end">
			<div className="max-w-[560px]">
				<div className="rounded-[8px] bg-bone px-4 py-3 text-[13.5px] leading-6 text-bone-foreground shadow-[0_16px_36px_rgba(20,21,23,0.18)]">
					{children}
				</div>
				<div className="mt-1 text-right font-mono text-[11px] text-faint">{time}</div>
			</div>
		</div>
	);
}

export function LightAssistantLabel({ round, time }: { round: string; time: string }) {
	return (
		<div className="flex items-center gap-2">
			<span className="icon-[lucide--orbit] size-3.5 text-primary" />
			<span className="font-display text-[11px] font-semibold tracking-tight text-surface-foreground">pureharness</span>
			<span className="h-3 w-px bg-line" />
			<span className="font-mono text-[11px] text-faint">{round} · {time}</span>
		</div>
	);
}

export function LightReasoning({ summary = "", text, live = false }: { summary?: string; text?: string; live?: boolean }) {
	if (live) {
		return (
			<div className="border-l border-primary/35 pl-3">
				<div className="flex items-center gap-2 text-[11px] text-primary">
					<span className="icon-[lucide--brain] size-3.5" />
					思考中
					<span className="size-1 animate-breathe rounded-full bg-primary" />
				</div>
				<p className="mt-1 text-[11.5px] italic leading-5 text-muted">{text}</p>
			</div>
		);
	}
	return (
		<button className="flex items-center gap-2 rounded-[5px] py-0.5 text-left text-[11px] text-muted hover:text-surface-foreground">
			<span className="icon-[lucide--brain] size-3.5" />
			<span>思考 6.2s</span>
			<span className="text-faint">·</span>
			<span className="text-faint">{summary}</span>
			<span className="icon-[lucide--chevron-right] size-3 text-faint" />
		</button>
	);
}

export function LightLoopSpine({ children }: { children: ReactNode }) {
	return (
		<div className="relative space-y-2 pl-6">
			<div className="absolute bottom-2 left-[5px] top-2 w-px overflow-hidden bg-line">
				<div className="h-10 w-px animate-rail bg-gradient-to-b from-transparent via-primary to-transparent" />
			</div>
			{children}
		</div>
	);
}

export function LightLoopNode({
	tone = "default",
	children,
}: {
	tone?: "default" | "success" | "error" | "running";
	children: ReactNode;
}) {
	const dot =
		tone === "success"
			? "border-success bg-success"
			: tone === "error"
				? "border-danger bg-danger"
				: tone === "running"
					? "border-primary bg-primary animate-breathe shadow-[0_0_0_4px_rgba(37,87,255,0.14)]"
					: "border-primary/60 bg-surface";
	return (
		<div className="relative">
			<span className={`absolute -left-[22px] top-[15px] size-[7px] rounded-full border ${dot}`} />
			{children}
		</div>
	);
}
