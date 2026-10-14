import { useState, useRef, useEffect } from 'react';
import { useTheme, type ThemeMode } from '@/theme';
import { ACCENT_PRESETS } from '@/app/accents';
import { useNav } from '@/nav';
import { useSidebar } from '@/components/ui/sidebar';
import { cn } from '@/lib/utils';
import {
  Sun,
  Moon,
  Laptop,
  Sparkles,
  Sliders,
  Check,
  Palette,
} from 'lucide-react';

export function ThemeSelectorPopover() {
  const { themeMode, resolvedTheme, accent, setThemeMode, setAccent } = useTheme();
  const { navigate } = useNav();
  const { state } = useSidebar();
  const isCollapsed = state === 'collapsed';

  const [open, setOpen] = useState(false);
  const containerRef = useRef<HTMLDivElement>(null);

  // Close on outside click
  useEffect(() => {
    if (!open) return;
    const handleClickOutside = (e: MouseEvent) => {
      if (containerRef.current && !containerRef.current.contains(e.target as Node)) {
        setOpen(false);
      }
    };
    document.addEventListener('mousedown', handleClickOutside);
    return () => document.removeEventListener('mousedown', handleClickOutside);
  }, [open]);

  const activePreset = ACCENT_PRESETS.find((p) => p.id === accent) ?? ACCENT_PRESETS[0]!;

  const THEMES: { id: ThemeMode; label: string; icon: any }[] = [
    { id: 'dark', label: 'Dark', icon: Moon },
    { id: 'black', label: 'Black', icon: Sparkles },
    { id: 'light', label: 'Light', icon: Sun },
    { id: 'system', label: 'Auto', icon: Laptop },
  ];

  return (
    <div ref={containerRef} className={cn('relative', isCollapsed ? 'w-auto' : 'w-full')}>
      {/* Trigger Button - Responsive to expanded and collapsed rail states */}
      <button
        type="button"
        onClick={() => setOpen(!open)}
        className={cn(
          'flex items-center border border-border/80 bg-card/80 text-muted-foreground transition-all hover:bg-muted/40 hover:text-foreground',
          isCollapsed
            ? 'h-8 w-8 justify-center p-0'
            : 'h-7.5 w-full justify-between px-2.5 text-xs',
          open && 'border-primary/80 bg-muted/60 text-foreground ring-1 ring-primary/40',
        )}
        title={isCollapsed ? `Appearance · ${themeMode.toUpperCase()} (${activePreset.label})` : undefined}
        aria-label="Theme and accent selector"
      >
        {isCollapsed ? (
          <div className="relative flex items-center justify-center">
            {resolvedTheme === 'light' ? (
              <Sun size={14} className="text-amber-500" />
            ) : resolvedTheme === 'black' ? (
              <Sparkles size={14} className="text-primary" />
            ) : (
              <Moon size={14} className="text-primary" />
            )}
            <span
              className="absolute -bottom-1 -right-1 h-2 w-2 rounded-full border border-background shadow-xs"
              style={{ backgroundColor: activePreset.swatch }}
            />
          </div>
        ) : (
          <>
            <div className="flex items-center gap-2 min-w-0">
              {resolvedTheme === 'light' ? (
                <Sun size={12} className="shrink-0 text-amber-500" />
              ) : resolvedTheme === 'black' ? (
                <Sparkles size={12} className="shrink-0 text-primary" />
              ) : (
                <Moon size={12} className="shrink-0 text-primary" />
              )}
              <span className="font-mono text-[0.68rem] tracking-tight uppercase truncate">
                {themeMode === 'system' ? 'System' : resolvedTheme === 'black' ? 'OLED' : resolvedTheme}
              </span>
            </div>
            <div className="flex items-center gap-1.5 shrink-0">
              <span
                className="h-2.5 w-2.5 rounded-full border border-black/30 shadow-xs"
                style={{ backgroundColor: activePreset.swatch }}
                title={`Accent: ${activePreset.label}`}
              />
              <Palette size={10} className="opacity-60" />
            </div>
          </>
        )}
      </button>

      {/* Popover Menu - Floats right when collapsed, matches footer width when expanded */}
      {open && (
        <div
          className={cn(
            'absolute border border-border bg-[color:var(--wt-bg1)] p-2.5 shadow-2xl z-50 animate-in fade-in-0 zoom-in-95 duration-150',
            isCollapsed
              ? 'left-full bottom-0 ml-2.5 w-56'
              : 'bottom-full left-0 right-0 mb-1.5 w-full',
          )}
          style={{ backdropFilter: 'blur(12px)' }}
        >
          {/* Header */}
          <div className="flex items-center justify-between border-b border-border/80 pb-1.5 mb-2">
            <div className="flex items-center gap-1.5">
              <Sliders size={11} className="text-primary" />
              <span className="wt-meta text-[0.65rem] font-bold tracking-wider uppercase text-foreground">
                Appearance
              </span>
            </div>
            <span className="font-mono text-[0.6rem] text-muted-foreground uppercase">
              {activePreset.label}
            </span>
          </div>

          {/* Theme Mode Buttons */}
          <div className="mb-2">
            <div className="grid grid-cols-4 gap-1">
              {THEMES.map((t) => {
                const Icon = t.icon;
                const active = themeMode === t.id;
                return (
                  <button
                    key={t.id}
                    type="button"
                    onClick={() => setThemeMode(t.id)}
                    className={cn(
                      'flex flex-col items-center justify-center py-1.5 px-0.5 border transition-all text-center gap-0.5',
                      active
                        ? 'border-primary bg-[color:var(--wt-accent-soft)] text-foreground font-bold shadow-xs'
                        : 'border-border/60 bg-background/50 text-muted-foreground hover:bg-muted/40 hover:text-foreground',
                    )}
                  >
                    <Icon size={11} className={active ? 'text-primary' : 'text-muted-foreground'} />
                    <span className="font-mono text-[0.58rem] leading-none">{t.label}</span>
                  </button>
                );
              })}
            </div>
          </div>

          {/* 8 Accent Color Circles */}
          <div className="mb-2">
            <div className="grid grid-cols-8 gap-1 items-center justify-items-center p-1.5 border border-border/60 bg-background/40">
              {ACCENT_PRESETS.map((p) => {
                const isSelected = accent === p.id;
                return (
                  <button
                    key={p.id}
                    type="button"
                    onClick={() => setAccent(p.id)}
                    className={cn(
                      'h-4.5 w-4.5 rounded-full flex items-center justify-center transition-all relative border border-black/40 hover:scale-110 shrink-0',
                      isSelected && 'ring-2 ring-foreground scale-110 shadow-xs',
                    )}
                    style={{ backgroundColor: p.swatch }}
                    title={p.label}
                    aria-label={p.label}
                  >
                    {isSelected ? (
                      <Check
                        size={8}
                        className={cn(
                          'stroke-[3]',
                          p.id === 'amber' || p.id === 'green' || p.id === 'coral'
                            ? 'text-black'
                            : 'text-white',
                        )}
                      />
                    ) : null}
                  </button>
                );
              })}
            </div>
          </div>

          {/* Footer Shortcut Link */}
          <div className="border-t border-border/80 pt-1.5 flex items-center justify-between">
            <button
              type="button"
              onClick={() => {
                setOpen(false);
                navigate('settings', { panel: 'appearance' });
              }}
              className="wt-meta text-[0.62rem] text-primary hover:underline flex items-center gap-1 font-semibold"
            >
              Full Appearance Studio →
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
