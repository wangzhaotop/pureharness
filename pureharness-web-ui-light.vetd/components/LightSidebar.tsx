import { Link } from "react-router";
import { sessionGroups } from "./data";

export function LightSidebar() {
	return (
		<aside className="relative flex w-[248px] shrink-0 flex-col border-r border-line bg-panel/55">
			<div className="px-4 pb-3 pt-4">
				<div className="flex items-center justify-between">
					<Link to="/" className="flex items-center gap-2.5">
						<span className="icon-[lucide--orbit] size-5 text-primary" />
						<span className="font-display text-[16px] font-semibold tracking-tight">pureharness</span>
					</Link>
					<button className="flex size-7 items-center justify-center rounded-[6px] text-muted hover:bg-raised">
						<span className="icon-[lucide--settings-2] size-4" />
					</button>
				</div>
				<Link
					to="/"
					className="mt-4 flex h-9 items-center gap-2 rounded-[7px] border border-line bg-raised px-3 text-[13px] text-surface-foreground shadow-[0_1px_0_rgba(20,21,23,0.04)] hover:border-primary/40"
				>
					<span className="icon-[lucide--plus] size-4 text-primary" />
					新建会话
					<span className="ml-auto font-mono text-[11px] text-faint">⌘N</span>
				</Link>
			</div>

			<div className="px-4">
				<div className="flex h-8 items-center gap-2 rounded-[7px] border border-line/70 bg-surface/70 px-2.5 text-muted">
					<span className="icon-[lucide--search] size-3.5" />
					<span className="text-[12px]">搜索会话</span>
					<span className="ml-auto font-mono text-[11px] text-faint">/</span>
				</div>
			</div>

			<nav className="mt-3 min-h-0 flex-1 overflow-hidden px-2.5 pb-2">
				{sessionGroups.map((group) => (
					<div key={group.label} className="mb-4">
						<div className="px-2 pb-1.5 text-[11px] text-faint">{group.label}</div>
						<div className="space-y-0.5">
							{group.items.map((item) => (
								<Link
									key={item.id}
									to="/"
									className={`block rounded-[7px] px-2.5 py-2 ${
										item.active
											? "bg-raised text-surface-foreground shadow-[0_1px_0_rgba(20,21,23,0.05)]"
											: "text-muted hover:bg-raised/70"
									}`}
								>
									<div className="flex items-center gap-2">
										<span className="truncate text-[12.5px]">{item.title}</span>
										{item.active ? <span className="ml-auto size-1.5 shrink-0 rounded-full bg-primary" /> : null}
									</div>
									<div className="mt-0.5 font-mono text-[11px] text-faint">{item.meta}</div>
								</Link>
							))}
						</div>
					</div>
				))}
			</nav>

			<div className="border-t border-line p-3">
				<div className="flex items-center gap-2 rounded-[7px] border border-line bg-raised px-2.5 py-2">
					<span className="size-1.5 rounded-full bg-success" />
					<span className="text-[12px] text-surface-foreground">deepseek-chat</span>
					<span className="ml-auto rounded-[3px] bg-primary/10 px-1.5 py-0.5 font-mono text-[11px] text-primary">API</span>
				</div>
				<button className="mt-1.5 flex w-full items-center gap-2 rounded-[7px] px-2 py-2 text-left text-[12px] text-muted hover:bg-raised">
					<span className="icon-[lucide--shield-check] size-4 text-primary" />
					<span>变更前确认</span>
					<span className="ml-auto icon-[lucide--chevron-down] size-3.5" />
				</button>
			</div>
		</aside>
	);
}
