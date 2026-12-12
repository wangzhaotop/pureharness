import type { ReactNode } from "react";

export function UserMessage({ children, time }: { children: ReactNode; time: string }) {
	return (
		<div className="flex justify-end">
			<div className="max-w-[560px]">
				<div className="rounded-[10px] bg-bone px-4 py-3 text-[13.5px] leading-6 text-bone-foreground shadow-[0_10px_30px_rgba(0,0,0,0.22)]">
					{children}
				</div>
				<div className="mt-1 text-right font-mono text-[11px] text-faint">{time}</div>
			</div>
		</div>
	);
}

export function AssistantLabel({ round, time }: { round: string; time: string }) {
	return (
		<div className="flex items-center gap-2">
			<span className="icon-[lucide--orbit] size-3.5 text-primary" />
			<span className="font-display text-[11px] font-medium text-surface-foreground">pureharness</span>
			<span className="h-3 w-px bg-line" />
			<span className="font-mono text-[11px] text-faint">
				{round} · {time}
			</span>
		</div>
	);
}

export function Reasoning({
	summary = "",
	text,
	live = false,
}: {
	summary?: string;
	text?: string;
	live?: boolean;
}) {
	if (live) {
		return (
			<div className="border-l border-primary/30 pl-3">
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
		<button className="flex items-center gap-2 rounded-[6px] py-0.5 text-left text-[11px] text-muted hover:text-surface-foreground">
			<span className="icon-[lucide--brain] size-3.5" />
			<span>思考 6.2s</span>
			<span className="text-faint">·</span>
			<span className="text-faint">{summary}</span>
			<span className="icon-[lucide--chevron-right] size-3 text-faint" />
		</button>
	);
}

export function LoopSpine({ children }: { children: ReactNode }) {
	return (
		<div className="relative space-y-2 pl-6">
			<div className="absolute bottom-2 left-[5px] top-2 w-px bg-primary/25" />
			{children}
		</div>
	);
}

export function LoopNode({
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
					? "border-primary bg-primary animate-breathe"
					: "border-primary/60 bg-surface";
	return (
		<div className="relative">
			<span className={`absolute -left-[22px] top-[15px] size-[7px] rounded-full border ${dot}`} />
			{children}
		</div>
	);
}
