export function Logo({ size = 22, className = "" }: { size?: number; className?: string }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 64 64"
      className={className}
      aria-hidden="true"
      focusable="false"
    >
      <rect width="64" height="64" rx="15" fill="#2557FF" />
      <path
        d="M20 48V16h16.5c7.6 0 12.5 5.2 12.5 12.3 0 7.2-4.9 12.4-12.5 12.4H28"
        fill="none"
        stroke="#F7F5EE"
        strokeWidth="6"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
      <circle cx="47.5" cy="47.5" r="4.5" fill="#BFD0FF" />
    </svg>
  );
}
