import { useState } from 'react';
import { Sheet, SheetContent, SheetTitle } from '@/components/ui/sheet';
import { MetaButton, MetaLink } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import type { ModItem } from './types';
import {
  Boxes,
  ExternalLink,
  GitBranch,
  FileCode,
  AlertTriangle,
  RotateCcw,
  Save,
  CheckCircle2,
  Copy,
  Layers,
} from 'lucide-react';
import { cn } from '@/lib/utils';

export function ModDetailSheet({
  mod,
  open,
  onOpenChange,
  isStaged,
  onToggleStage,
}: {
  mod: ModItem | null;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  isStaged: boolean;
  onToggleStage: (id: string) => void;
}) {
  const [tab, setTab] = useState<'overview' | 'config' | 'logs'>('overview');
  const [configMode, setConfigMode] = useState<'form' | 'raw'>('form');
  const [rawToml, setRawToml] = useState<string>(mod?.rawToml ?? '');
  const [savedConfig, setSavedConfig] = useState(false);
  const [copiedStack, setCopiedStack] = useState<number | null>(null);

  // Sync toml state when mod changes
  if (mod && mod.rawToml && rawToml === '' && tab === 'config') {
    setRawToml(mod.rawToml);
  }

  if (!mod) return null;

  const handleSaveConfig = () => {
    setSavedConfig(true);
    setTimeout(() => setSavedConfig(false), 1500);
  };

  const copyToClipboard = (text: string, index: number) => {
    navigator.clipboard.writeText(text);
    setCopiedStack(index);
    setTimeout(() => setCopiedStack(null), 1500);
  };

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent className="w-full sm:max-w-2xl border-l border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-0 text-foreground shadow-2xl flex flex-col h-full rounded-none">
        {/* Header */}
        <div className="border-b border-[color:var(--wt-line)] p-5 bg-[color:var(--wt-bg0)] space-y-3">
          <div className="flex items-start justify-between gap-3">
            <div>
              <div className="flex items-center gap-2 flex-wrap">
                <Boxes size={18} className="text-primary shrink-0" />
                <SheetTitle className="font-heading text-lg font-bold tracking-wide m-0">
                  {mod.name}
                </SheetTitle>
                <Badge variant="outline" className="font-mono text-[0.68rem] uppercase font-bold border-[color:var(--wt-line)] text-muted-foreground">
                  {mod.id}
                </Badge>
                <Badge
                  variant="outline"
                  className={cn(
                    'font-mono text-[0.68rem] uppercase font-bold',
                    mod.side === 'both' ? 'border-primary/40 text-primary bg-primary/10' :
                    mod.side === 'server' ? 'border-sky-500/40 text-sky-400 bg-sky-500/10' :
                    'border-amber-500/40 text-amber-400 bg-amber-500/10'
                  )}
                >
                  {mod.side}
                </Badge>
              </div>
              <p className="mt-1 font-sans text-xs text-muted-foreground leading-relaxed m-0">
                {mod.description}
              </p>
            </div>

            {/* Stage update CTA */}
            {mod.updateImpact ? (
              <MetaButton
                type="button"
                onClick={() => onToggleStage(mod.id)}
                className={cn(
                  'text-xs py-1.5 px-3 font-bold whitespace-nowrap active:scale-[0.98]',
                  isStaged ? 'border-primary bg-primary/20 text-primary' : 'border-[color:var(--wt-line)]'
                )}
              >
                <RotateCcw size={12} className="mr-1.5 inline" />
                {isStaged ? 'Staged for Reboot' : `Stage ${mod.latest}`}
              </MetaButton>
            ) : null}
          </div>

          {/* Metadata quick row */}
          <div className="flex flex-wrap items-center gap-x-4 gap-y-1 pt-1 text-xs font-mono text-muted-foreground">
            <span>Author: <strong className="text-foreground">{mod.author}</strong></span>
            <span>·</span>
            <span>Version: <strong className="text-foreground">{mod.version}</strong></span>
            <span>·</span>
            <span>Jar: <strong className="text-foreground">{mod.jar}</strong> ({mod.sizeMb} MB)</span>
            <span>·</span>
            <span>License: <strong className="text-foreground">{mod.license}</strong></span>
          </div>

          {/* External links */}
          <div className="flex items-center gap-3 pt-1 text-xs font-mono">
            {mod.modrinthUrl && (
              <a
                href={mod.modrinthUrl}
                target="_blank"
                rel="noreferrer"
                className="text-primary hover:underline flex items-center gap-1"
              >
                Modrinth <ExternalLink size={10} />
              </a>
            )}
            {mod.sourceUrl && (
              <a
                href={mod.sourceUrl}
                target="_blank"
                rel="noreferrer"
                className="text-muted-foreground hover:text-foreground flex items-center gap-1"
              >
                Source <ExternalLink size={10} />
              </a>
            )}
            {mod.issuesUrl && (
              <a
                href={mod.issuesUrl}
                target="_blank"
                rel="noreferrer"
                className="text-muted-foreground hover:text-foreground flex items-center gap-1"
              >
                Issues <ExternalLink size={10} />
              </a>
            )}
          </div>
        </div>

        {/* 3-Tab Navigator */}
        <div className="flex items-center gap-1 border-b border-[color:var(--wt-line)] px-5 bg-[color:var(--wt-bg3)]">
          <button
            type="button"
            onClick={() => setTab('overview')}
            className={cn(
              'py-2.5 px-3 text-xs font-mono uppercase font-bold border-b-2 transition-colors cursor-pointer',
              tab === 'overview'
                ? 'border-primary text-primary'
                : 'border-transparent text-muted-foreground hover:text-foreground'
            )}
          >
            <GitBranch size={12} className="inline mr-1.5" />
            Overview & Deps
          </button>

          <button
            type="button"
            onClick={() => {
              setTab('config');
              if (mod.rawToml) setRawToml(mod.rawToml);
            }}
            disabled={!mod.hasConfig}
            className={cn(
              'py-2.5 px-3 text-xs font-mono uppercase font-bold border-b-2 transition-colors',
              !mod.hasConfig ? 'opacity-40 cursor-not-allowed border-transparent text-muted-foreground' :
              tab === 'config'
                ? 'border-primary text-primary cursor-pointer'
                : 'border-transparent text-muted-foreground hover:text-foreground cursor-pointer'
            )}
          >
            <FileCode size={12} className="inline mr-1.5" />
            TOML Config {mod.hasConfig ? '' : '(None)'}
          </button>

          <button
            type="button"
            onClick={() => setTab('logs')}
            className={cn(
              'py-2.5 px-3 text-xs font-mono uppercase font-bold border-b-2 transition-colors cursor-pointer',
              tab === 'logs'
                ? 'border-primary text-primary'
                : 'border-transparent text-muted-foreground hover:text-foreground'
            )}
          >
            <AlertTriangle size={12} className="inline mr-1.5" />
            Log Traces ({mod.logErrors?.length ?? 0})
          </button>
        </div>

        {/* Tab 1: Overview & Dependencies Tree */}
        {tab === 'overview' && (
          <div className="flex-1 overflow-y-auto p-5 space-y-5 font-mono text-xs">
            {/* Update details if available */}
            {mod.updateImpact && (
              <div className="p-4 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] space-y-2">
                <div className="flex items-center justify-between">
                  <span className="font-bold text-foreground flex items-center gap-1.5">
                    <span className="h-2 w-2 bg-emerald-400 inline-block" />
                    Update Available: {mod.version} → {mod.latest}
                  </span>
                  <Badge
                    variant="outline"
                    className={cn(
                      'text-[0.68rem] uppercase font-bold',
                      mod.updateImpact === 'safe' ? 'border-emerald-500/40 text-emerald-400 bg-emerald-500/10' :
                      mod.updateImpact === 'caution' ? 'border-amber-500/40 text-amber-400 bg-amber-500/10' :
                      'border-rose-500/40 text-rose-400 bg-rose-500/10'
                    )}
                  >
                    {mod.updateImpact} Impact
                  </Badge>
                </div>
                <p className="font-sans text-xs text-muted-foreground m-0">
                  {mod.impactReason}
                </p>
              </div>
            )}

            {/* Warnings */}
            {mod.connectorWarning && (
              <div className="p-3.5 bg-amber-950/30 border border-amber-500/40 text-amber-300 text-xs font-sans space-y-1">
                <strong className="block font-mono text-amber-400 uppercase font-bold">Sinytra Connector Flag</strong>
                <p className="m-0">{mod.connectorWarning}</p>
              </div>
            )}

            {/* Dependencies (Needs) */}
            <div className="space-y-2">
              <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
                Dependencies (Needs · {mod.dependencies.length})
              </p>
              {mod.dependencies.length === 0 ? (
                <p className="text-muted-foreground">Zero declared dependencies.</p>
              ) : (
                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] divide-y divide-[color:var(--wt-line)]">
                  {mod.dependencies.map((dep) => (
                    <div key={dep.id} className="p-2.5 flex items-center justify-between">
                      <div className="flex items-center gap-2">
                        <span className="text-primary">↳</span>
                        <span className="font-bold text-foreground">{dep.name}</span>
                        <span className="text-muted-foreground text-[0.7rem]">({dep.id})</span>
                      </div>
                      <div className="flex items-center gap-2">
                        <span className="text-muted-foreground tabular-nums">{dep.version}</span>
                        <Badge variant="outline" className="text-[0.62rem] uppercase font-bold border-[color:var(--wt-line)]">
                          {dep.type}
                        </Badge>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* Dependents (Needed By) */}
            <div className="space-y-2">
              <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
                Dependents (Needed By · {mod.dependents.length})
              </p>
              {mod.dependents.length === 0 ? (
                <p className="text-muted-foreground">No other mods depend on {mod.name}.</p>
              ) : (
                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] divide-y divide-[color:var(--wt-line)]">
                  {mod.dependents.map((dep) => (
                    <div key={dep.id} className="p-2.5 flex items-center justify-between">
                      <div className="flex items-center gap-2">
                        <span className="text-amber-400">↵</span>
                        <span className="font-bold text-foreground">{dep.name}</span>
                      </div>
                      <span className="text-muted-foreground text-[0.7rem]">{dep.id}</span>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* Nested Jars (Jar-in-Jar) */}
            {mod.nestedJars && mod.nestedJars.length > 0 && (
              <div className="space-y-2">
                <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
                  Nested Jars (Jar-in-Jar · {mod.nestedJars.length})
                </p>
                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] divide-y divide-[color:var(--wt-line)]">
                  {mod.nestedJars.map((nj) => (
                    <div key={nj.id} className="p-2.5 flex items-center justify-between">
                      <div className="flex items-center gap-2">
                        <Layers size={13} className="text-primary" />
                        <span className="font-bold text-foreground">{nj.name}</span>
                        <span className="text-muted-foreground text-[0.7rem]">{nj.jar}</span>
                      </div>
                      <span className="text-muted-foreground tabular-nums">{nj.version}</span>
                    </div>
                  ))}
                </div>
              </div>
            )}
          </div>
        )}

        {/* Tab 2: Live TOML Config Editor */}
        {tab === 'config' && (
          <div className="flex-1 flex flex-col min-h-0 bg-[color:var(--wt-bg0)] font-mono text-xs">
            {/* Editor Toolbar */}
            <div className="flex items-center justify-between border-b border-[color:var(--wt-line)] px-4 py-2 bg-[color:var(--wt-bg3)]">
              <span className="text-muted-foreground">{mod.configPath}</span>
              <div className="flex items-center gap-2">
                <div className="flex items-center border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
                  <button
                    type="button"
                    onClick={() => setConfigMode('form')}
                    className={cn(
                      'px-2 py-0.5 text-xs transition-colors cursor-pointer',
                      configMode === 'form' ? 'bg-primary/20 text-primary font-bold' : 'text-muted-foreground'
                    )}
                  >
                    Visual Form
                  </button>
                  <button
                    type="button"
                    onClick={() => setConfigMode('raw')}
                    className={cn(
                      'px-2 py-0.5 text-xs transition-colors cursor-pointer',
                      configMode === 'raw' ? 'bg-primary/20 text-primary font-bold' : 'text-muted-foreground'
                    )}
                  >
                    Raw TOML
                  </button>
                </div>
                <MetaButton
                  type="button"
                  onClick={handleSaveConfig}
                  className="text-xs py-0.5 px-2.5 font-bold active:scale-[0.98]"
                >
                  {savedConfig ? (
                    <>
                      <CheckCircle2 size={11} className="mr-1 inline text-emerald-400" />
                      Saved .bak
                    </>
                  ) : (
                    <>
                      <Save size={11} className="mr-1 inline text-primary" />
                      Save Config
                    </>
                  )}
                </MetaButton>
              </div>
            </div>

            {/* Config Content */}
            <div className="flex-1 overflow-y-auto p-4">
              {configMode === 'raw' ? (
                <textarea
                  value={rawToml}
                  onChange={(e) => setRawToml(e.target.value)}
                  className="w-full h-full min-h-[18rem] bg-zinc-950 border border-[color:var(--wt-line)] p-3 text-zinc-200 font-mono text-xs leading-relaxed focus:outline-none focus:border-primary resize-none"
                  spellCheck={false}
                />
              ) : (
                <div className="space-y-4">
                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-3 space-y-3">
                    <p className="font-bold text-foreground uppercase tracking-wider text-[0.7rem] border-b border-[color:var(--wt-line)] pb-1 m-0">
                      General Settings
                    </p>
                    <div className="grid grid-cols-[1fr_auto] items-center gap-3">
                      <div>
                        <span className="font-bold text-foreground">enableFeatureBuffs</span>
                        <p className="text-[0.68rem] text-muted-foreground m-0">Enable custom food/kinetic buffs on server tick</p>
                      </div>
                      <input type="checkbox" defaultChecked className="accent-primary h-4 w-4 cursor-pointer" />
                    </div>
                    <div className="grid grid-cols-[1fr_auto] items-center gap-3">
                      <div>
                        <span className="font-bold text-foreground">maxStressCapacity</span>
                        <p className="text-[0.68rem] text-muted-foreground m-0">Maximum stress capacity per network</p>
                      </div>
                      <input type="number" defaultValue={4096000} className="w-28 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] px-2 py-1 text-right font-mono" />
                    </div>
                  </div>
                </div>
              )}
            </div>
          </div>
        )}

        {/* Tab 3: Attributed Log Traces */}
        {tab === 'logs' && (
          <div className="flex-1 overflow-y-auto p-5 space-y-4 font-mono text-xs">
            {!mod.logErrors || mod.logErrors.length === 0 ? (
              <div className="p-8 text-center text-muted-foreground">
                <CheckCircle2 size={24} className="mx-auto mb-2 text-emerald-400 opacity-80" />
                <p className="font-bold text-foreground m-0">Zero Errors Attributed to {mod.name}</p>
                <p className="text-[0.7rem] mt-1">No warnings or exceptions found in latest.log or debug.log.</p>
              </div>
            ) : (
              mod.logErrors.map((err, i) => (
                <div key={i} className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-4 space-y-2.5">
                  <div className="flex items-center justify-between">
                    <div className="flex items-center gap-2">
                      <Badge
                        variant="outline"
                        className={cn(
                          'text-[0.65rem] uppercase font-bold',
                          err.level === 'ERROR' ? 'border-rose-500/40 text-rose-400 bg-rose-500/10' :
                          'border-amber-500/40 text-amber-400 bg-amber-500/10'
                        )}
                      >
                        {err.level} ({err.count}x)
                      </Badge>
                      <span className="font-bold text-foreground">{err.message}</span>
                    </div>
                    <span className="text-muted-foreground text-[0.7rem]">{err.time}</span>
                  </div>

                  <div className="relative">
                    <pre className="p-3 bg-zinc-950 border border-[color:var(--wt-line)] text-zinc-300 text-[0.68rem] leading-relaxed overflow-x-auto select-text m-0">
                      {err.stack}
                    </pre>
                    <button
                      type="button"
                      onClick={() => copyToClipboard(err.stack, i)}
                      className="absolute top-2 right-2 p-1 bg-zinc-900 border border-zinc-700 text-zinc-300 hover:text-white cursor-pointer text-[0.65rem] flex items-center gap-1"
                    >
                      {copiedStack === i ? <CheckCircle2 size={10} className="text-emerald-400" /> : <Copy size={10} />}
                      {copiedStack === i ? 'Copied' : 'Copy'}
                    </button>
                  </div>
                </div>
              ))
            )}
          </div>
        )}

        {/* Footer */}
        <div className="mt-auto border-t border-[color:var(--wt-line)] px-5 py-3 bg-[color:var(--wt-bg0)] flex items-center justify-between">
          <span className="font-mono text-xs text-muted-foreground">
            Jar hash verified via Modrinth API
          </span>
          <MetaLink
            type="button"
            onClick={() => onOpenChange(false)}
            className="text-xs font-bold cursor-pointer"
          >
            Close Sheet ✕
          </MetaLink>
        </div>
      </SheetContent>
    </Sheet>
  );
}
