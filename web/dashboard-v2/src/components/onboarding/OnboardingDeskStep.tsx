import type { JSX } from 'react';
import { Check, Clock, Laptop, Moon, Palette, Sparkles, Sun } from 'lucide-react';
import { ACCENT_PRESETS } from '@/app/accents';
import { useDashboardTimezone } from '@/app/timezone';
import { Plate } from '@/components/Plate';
import { cn } from '@/lib/utils';
import { useTheme } from '@/theme';

export function OnboardingDeskStep(): JSX.Element {
  const { themeMode, resolvedTheme, accent, setThemeMode, setAccent } = useTheme();
  const { preference, resolvedZone, setBrowser, setUtc, setIana, availableZones } =
    useDashboardTimezone();

  const tzMode = preference.mode === 'iana' ? 'iana' : preference.mode;
  const tzZoneValue =
    preference.mode === 'iana' ? preference.zone || resolvedZone : resolvedZone;

  return (
    <div className="space-y-5">
      <div>
        <span className="wt-meta text-primary font-bold">Your desk</span>
        <h2 className="mt-1 wt-display text-xl">Theme, accent, and timezone</h2>
      </div>

      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        Pick how WatchTower looks. Changes apply immediately and stay with this account. Next
        doesn&apos;t save anything extra.
      </p>

      <Plate className="p-4 space-y-3">
        <div className="flex items-center justify-between border-b border-border pb-2">
          <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
            <Palette size={15} className="text-primary" /> Theme
          </h3>
          <span className="font-mono text-[0.68rem] text-muted-foreground">
            Active:{' '}
            <span className="text-foreground font-bold uppercase">{themeMode}</span> ({resolvedTheme})
          </span>
        </div>

        <div className="grid gap-3 sm:grid-cols-2">
          {[
            {
              id: 'dark' as const,
              label: 'Dark Tactical',
              sub: 'Industrial slate (#141416)',
              icon: Moon,
              previewBg: 'bg-[#141416]',
              previewCard: 'bg-[#1c1c20]',
              previewLine: 'border-[#3f3f46]',
            },
            {
              id: 'black' as const,
              label: 'Black (OLED)',
              sub: 'Pure pitch black (#000000)',
              icon: Sparkles,
              previewBg: 'bg-[#000000]',
              previewCard: 'bg-[#09090b]',
              previewLine: 'border-[#27272a]',
            },
            {
              id: 'light' as const,
              label: 'Swiss Light Print',
              sub: 'Cool paper print (#f4f4f5)',
              icon: Sun,
              previewBg: 'bg-[#f4f4f5]',
              previewCard: 'bg-[#ffffff]',
              previewLine: 'border-[#d4d4d8]',
            },
            {
              id: 'system' as const,
              label: 'Follow your OS',
              sub: 'Matches the operating system',
              icon: Laptop,
              previewBg: 'bg-[#141416]',
              previewCard: 'bg-[#1c1c20]',
              previewLine: 'border-[#3f3f46]',
            },
          ].map((t) => {
            const Icon = t.icon;
            const isSelected = themeMode === t.id;
            return (
              <div
                key={t.id}
                role="button"
                tabIndex={0}
                onClick={() => setThemeMode(t.id)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' || e.key === ' ') {
                    e.preventDefault();
                    setThemeMode(t.id);
                  }
                }}
                className={cn(
                  'cursor-pointer border p-3 space-y-2.5 transition-all select-none',
                  isSelected
                    ? 'border-primary bg-[color:var(--wt-accent-soft)] ring-1 ring-primary'
                    : 'border-border bg-card hover:border-border/80 hover:bg-muted/30',
                )}
              >
                <div
                  className={cn(
                    'h-16 w-full border p-2 flex flex-col justify-between overflow-hidden relative',
                    t.previewBg,
                    t.previewLine,
                  )}
                >
                  <div className="flex items-center justify-between">
                    <div className="flex items-center gap-1">
                      <span className="h-1.5 w-1.5 rounded-full bg-primary" />
                      <div className="h-1.5 w-8 rounded-none bg-muted-foreground/40" />
                    </div>
                    <span className="font-mono text-[0.55rem] text-muted-foreground">WT</span>
                  </div>
                  <div className="grid grid-cols-2 gap-1">
                    <div className={cn('h-6 border p-1', t.previewCard, t.previewLine)}>
                      <div className="h-1 w-5 bg-primary/70 mb-1" />
                      <div className="h-2 w-8 bg-muted-foreground/30" />
                    </div>
                    <div className={cn('h-6 border p-1', t.previewCard, t.previewLine)}>
                      <div className="h-1 w-4 bg-[color:var(--wt-ok)] mb-1" />
                      <div className="h-2 w-7 bg-muted-foreground/30" />
                    </div>
                  </div>
                  {isSelected ? (
                    <div className="absolute top-1 right-1 h-4 w-4 bg-primary flex items-center justify-center">
                      <Check size={10} className="text-primary-foreground stroke-[3]" />
                    </div>
                  ) : null}
                </div>

                <div className="space-y-0.5">
                  <div className="flex items-center gap-1.5">
                    <Icon size={13} className={isSelected ? 'text-primary' : 'text-muted-foreground'} />
                    <span className="font-mono text-xs font-bold text-foreground">{t.label}</span>
                  </div>
                  <p className="text-[0.68rem] text-muted-foreground">{t.sub}</p>
                </div>
              </div>
            );
          })}
        </div>
      </Plate>

      <Plate className="p-4 space-y-3">
        <div className="flex items-center justify-between border-b border-border pb-2">
          <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
            <Palette size={15} className="text-primary" /> Accent
          </h3>
          <span className="font-mono text-[0.68rem] font-bold uppercase text-primary">
            {ACCENT_PRESETS.find((p) => p.id === accent)?.label ?? accent}
          </span>
        </div>

        <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
          {ACCENT_PRESETS.map((p) => {
            const isSelected = accent === p.id;
            return (
              <button
                key={p.id}
                type="button"
                onClick={() => setAccent(p.id)}
                className={cn(
                  'flex flex-col items-start p-2 border text-left transition-all relative select-none',
                  isSelected
                    ? 'border-foreground bg-muted/60 shadow-xs ring-1 ring-foreground/60'
                    : 'border-border bg-card hover:bg-muted/30 hover:border-border/80',
                )}
              >
                <div className="flex items-center justify-between w-full mb-1.5">
                  <span
                    className="h-4 w-4 rounded-full border border-black/30 shadow-xs flex items-center justify-center"
                    style={{ backgroundColor: p.swatch }}
                  >
                    {isSelected ? <Check size={10} className="text-black stroke-[3]" /> : null}
                  </span>
                  <span className="font-mono text-[0.62rem] text-muted-foreground uppercase">{p.id}</span>
                </div>
                <span className="font-mono text-xs font-semibold text-foreground truncate w-full">
                  {p.label}
                </span>
              </button>
            );
          })}
        </div>
      </Plate>

      <Plate className="p-4 space-y-3">
        <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
          <Clock size={15} className="text-primary" /> Timezone
        </h3>
        <p className="font-mono text-xs text-muted-foreground">
          Only used for schedule and restart advice times. Stored data stays UTC. Resolved:{' '}
          <span className="text-foreground font-bold">{resolvedZone}</span>
        </p>
        <div className="grid grid-cols-3 gap-2 font-mono text-xs">
          <button
            type="button"
            onClick={() => setBrowser()}
            className={cn(
              'border px-2 py-1.5 text-center transition-colors',
              tzMode === 'browser'
                ? 'border-primary bg-accent text-accent-foreground font-semibold'
                : 'border-border text-muted-foreground',
            )}
          >
            Browser local
          </button>
          <button
            type="button"
            onClick={() => setUtc()}
            className={cn(
              'border px-2 py-1.5 text-center transition-colors',
              tzMode === 'utc'
                ? 'border-primary bg-accent text-accent-foreground font-semibold'
                : 'border-border text-muted-foreground',
            )}
          >
            UTC
          </button>
          <button
            type="button"
            onClick={() => setIana(tzZoneValue || resolvedZone || 'UTC')}
            className={cn(
              'border px-2 py-1.5 text-center transition-colors',
              tzMode === 'iana'
                ? 'border-primary bg-accent text-accent-foreground font-semibold'
                : 'border-border text-muted-foreground',
            )}
          >
            Specific timezone
          </button>
        </div>
        <div>
          <label className="block text-muted-foreground mb-1 font-mono text-xs">IANA zone</label>
          <select
            disabled={tzMode !== 'iana'}
            value={tzZoneValue}
            onChange={(e) => setIana(e.target.value)}
            className="h-8 w-full border border-border bg-card px-2 text-foreground focus:border-primary focus:outline-none disabled:opacity-50 font-mono text-xs"
          >
            {availableZones.map((z) => (
              <option key={z} value={z}>
                {z}
              </option>
            ))}
          </select>
        </div>
      </Plate>
    </div>
  );
}
