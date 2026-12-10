import iconsJson from '../../shared/icons.json';

const ICONS = iconsJson as Record<string, string>;
export type IconName = keyof typeof iconsJson;

export function Icon({ name, size = 24, class: cls, stroke = 2 }: { name: string; size?: number; class?: string; stroke?: number }) {
  const d = ICONS[name] || ICONS.zap;
  return (
    <svg class={cls} width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor"
      stroke-width={stroke} stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
      <path d={d} />
    </svg>
  );
}

/** "if" monogram on accent gradient (the app icon). */
export function Logo({ size = 36 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 48 48" aria-label="ifbbb" role="img">
      <defs>
        <linearGradient id="lg-if" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stop-color="#8FA6FF" />
          <stop offset="0.55" stop-color="#6C8CFF" />
          <stop offset="1" stop-color="#3D5CFF" />
        </linearGradient>
      </defs>
      <rect width="48" height="48" rx="15" fill="url(#lg-if)" />
      <g transform="translate(6 6) scale(1.5)" fill="none" stroke="#fff" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round">
        <path d={ICONS.if_logo} />
      </g>
    </svg>
  );
}

export function Ring({ value, size = 64, stroke = 7, color = 'var(--accent)', children }: { value: number; size?: number; stroke?: number; color?: string; children?: any }) {
  const r = (size - stroke) / 2;
  const c = 2 * Math.PI * r;
  const v = Math.max(0, Math.min(1, isFinite(value) ? value : 0));
  return (
    <div class="ring" style={{ width: size + 'px', height: size + 'px' }}>
      <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`}>
        <circle cx={size / 2} cy={size / 2} r={r} fill="none" stroke="var(--track)" stroke-width={stroke} />
        <circle class="ring-val" cx={size / 2} cy={size / 2} r={r} fill="none" stroke={color} stroke-width={stroke}
          stroke-linecap="round" stroke-dasharray={c} stroke-dashoffset={c * (1 - v)}
          transform={`rotate(-90 ${size / 2} ${size / 2})`} />
      </svg>
      <div class="ring-in">{children}</div>
    </div>
  );
}
