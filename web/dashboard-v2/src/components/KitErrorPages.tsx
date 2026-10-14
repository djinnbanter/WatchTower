import { useState, type ReactNode } from 'react';
import { useNav } from '@/nav';
import { Plate } from './Plate';
import { Button } from '@/components/ui/button';
import { MetaButton } from '@/components/ui/desk';
import { ErrorState } from '@/ui/patterns';
import { cn } from '@/lib/utils';
import './kit-error-pages.css';

type ErrorTone = 'neutral' | 'warn' | 'danger' | 'accent';

type ErrorVariant = {
  id: string;
  label: string;
  code: string;
  stamp: string;
  headline: string;
  detail: string;
  hint?: string;
  incidentRef?: string;
  tone: ErrorTone;
  stack?: string;
  primaryAction?: string;
  secondaryAction?: string;
  recovery: string;
  verdict: string;
  footnote: string;
};

const ERROR_VARIANTS: ErrorVariant[] = [
  {
    id: '404',
    label: '404',
    code: '404',
    stamp: 'CHUNK_VOID',
    headline: 'You walked into a void',
    detail:
      "This URL isn't a room. Nobody built it. The world generator looked at your query string, shrugged, and handed you air.",
    hint: 'mixin target not found: dashboard.route.WhereverYouThoughtThisWent',
    tone: 'accent',
    primaryAction: 'Teleport to Overview',
    secondaryAction: 'Ask the wiki',
    recovery: 'Walk back. Place a torch.',
    verdict: 'Chunk never generated',
    footnote: 'WatchTower will not load this chunk for you. We checked the seed. It is just empty.',
  },
  {
    id: '401',
    label: '401',
    code: '401',
    stamp: 'BADGE_EXPIRED',
    headline: 'The night watch forgot your face',
    detail:
      'No session. Cookie walked off. You were never signed in, or the desk restarted and wiped the guest book. Either way: prove it, then come back.',
    hint: 'this is not a lockout. 403 is a lockout. this is the front desk asking who you are.',
    tone: 'accent',
    primaryAction: 'Sign in',
    secondaryAction: 'Keep poking the gallery',
    recovery: 'Sign in. Then we put you back where you were.',
    verdict: 'Identity: blank. Door: waiting.',
    footnote:
      'In the real app this dumps you on the login screen. A funny 401 page that hides the password box is a bad night watch.',
  },
  {
    id: '403',
    label: '403',
    code: '403',
    stamp: 'BADGE_REJECT',
    headline: 'Nice try. Door is locked.',
    detail:
      "Your badge doesn't open this sector. The server owner has the key. We are not picking the lock, and we are not impressed that you typed the URL anyway.",
    hint: 'permission node: watchtower.desk.nope',
    tone: 'warn',
    primaryAction: 'Try another account',
    secondaryAction: 'Leave quietly',
    recovery: 'Ask the person who owns the jar',
    verdict: 'Clearance: denied. Twice.',
    footnote: 'If this is your server, you signed in as the wrong person. If it is not, stop rattling the handle.',
  },
  {
    id: '500',
    label: '500',
    code: '500',
    stamp: 'DESK_ON_FIRE',
    headline: 'The dashboard ate itself',
    detail:
      'Something in this UI exploded. Your Minecraft server is probably still ticking. This page is the one having a moment.',
    incidentRef: 'WT-NOT-A-CRASH-CRASH',
    tone: 'danger',
    primaryAction: 'Kick it (reload)',
    secondaryAction: 'Steal the incident id',
    recovery: 'Reload. If it comes back, we were being dramatic.',
    verdict: 'Desk fault. World likely fine.',
    footnote: 'This is not a world-corrupt. This is the website tripping over a cable it laid itself.',
  },
  {
    id: 'offline',
    label: 'Offline',
    code: 'NIL',
    stamp: 'RADIO_SILENCE',
    headline: "Nobody's home on :8787",
    detail:
      "WatchTower didn't pick up. Could be the SSH tunnel, the firewall, or the jar sitting in mods/ wondering why you never started the server.",
    hint: 'last ping: timeout. also your hopes.',
    tone: 'warn',
    primaryAction: 'Ping again',
    secondaryAction: 'How do I even connect',
    recovery: 'Tunnel up? Jar in mods/? Port 8787?',
    verdict: 'Signal: none. Lantern: out.',
    footnote: 'We cannot shout through a closed laptop. Open the dashboard on the machine that can see the server.',
  },
  {
    id: 'render',
    label: 'Render',
    code: 'YEET',
    stamp: 'COMPONENT_YEET',
    headline: 'A component yeeted',
    detail:
      'React threw. We caught it. The stack below is the crime scene. Coffee recommended. Blame optional.',
    incidentRef: 'RENDER-ATE-THE-PAINT',
    tone: 'danger',
    stack: `TypeError: Cannot read properties of undefined (reading 'phase')
    at StartupTimeline (Startup.tsx:412:18)
    at TheThingWeSworeWasFine (DeskShell.tsx:88:4)
    at renderWithHooks (react-dom: "please don't")`,
    primaryAction: 'Reload and pretend',
    recovery: 'Reload. If it yeets again, we have a real bug.',
    verdict: 'Paint failed. Server unbothered.',
    footnote: 'The JVM did not do this. A frontend file did this. We know which one. We are not naming names yet.',
  },
  {
    id: 'wiki',
    label: 'Wiki miss',
    code: '???',
    stamp: 'PAGE_DESPAWNED',
    headline: 'That guide despawned',
    detail:
      "No binder tab matches that slug. Either we never wrote it, you invented it, or it walked off like an unnamed item on the ground.",
    hint: 'wiki lookup: 0 hits. creativity: 1 hit.',
    tone: 'neutral',
    primaryAction: 'Back to Help home',
    recovery: 'Pick a real page from the list',
    verdict: 'Slug not in the binder',
    footnote: 'Help is a wiki, not a wish. If the page should exist, it is on the maintainer, not on this 404.',
  },
];

const VOID_CELLS = [0, 1, 1, 1, 0, 1, 1, 0, 1, 1, 1, 0, 0, 0, 1, 1, 1, 0, 1, 1, 0, 1, 1, 1, 0];

function HazardTape() {
  return <div className="kit-err__tape" aria-hidden />;
}

function DispatchLine({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex items-baseline justify-between gap-3 border-b border-border/70 pb-2">
      <span className="wt-meta text-[0.6rem] text-muted-foreground">{label}</span>
      <span className="text-right font-mono text-[0.68rem] text-foreground">{value}</span>
    </div>
  );
}

function Artifact({ variant }: { variant: ErrorVariant }) {
  if (variant.id === '404') {
    return (
      <div className="space-y-3">
        <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">CHUNK SCAN</p>
        <div className="kit-err__chunk" aria-hidden>
          {VOID_CELLS.map((filled, i) => (
            <div key={i} className={cn('kit-err__cell', !filled && 'kit-err__cell--void')} />
          ))}
        </div>
        <p className="m-0 font-mono text-[0.62rem] text-muted-foreground">center tile: structure void</p>
      </div>
    );
  }

  if (variant.id === '401') {
    return (
      <div className="space-y-3">
        <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">GUEST BOOK</p>
        <DispatchLine label="Who" value="nobody we recognize" />
        <DispatchLine label="Cookie" value="missing / stale" />
        <DispatchLine label="Next" value="sign in, then resume" />
        <span className="kit-err__rejected is-expired">EXPIRED</span>
      </div>
    );
  }

  if (variant.id === '403') {
    return (
      <div className="space-y-3">
        <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">DOOR LOG</p>
        <DispatchLine label="Badge" value="signed in, still no" />
        <DispatchLine label="Tried" value="the locked door" />
        <DispatchLine label="Result" value="still locked" />
        <span className="kit-err__rejected">DENIED</span>
      </div>
    );
  }

  if (variant.id === '500') {
    return (
      <div className="space-y-3">
        <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">CRASH CARD (FAKE)</p>
        <DispatchLine label="Who died" value="the website" />
        <DispatchLine label="World" value="probably fine" />
        <DispatchLine label="Blame" value="a JS file, sadly" />
        <p className="m-0 font-mono text-[0.62rem] leading-relaxed text-muted-foreground">
          If players are still mining, this is not their problem. It is ours.
        </p>
      </div>
    );
  }

  if (variant.id === 'offline') {
    return (
      <div className="space-y-3">
        <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">RADIO</p>
        <div className="kit-err__bars" aria-hidden>
          <div className="kit-err__bar h-2" />
          <div className="kit-err__bar h-4" />
          <div className="kit-err__bar h-6" />
          <div className="kit-err__bar h-8" />
          <div className="kit-err__bar h-10" />
        </div>
        <DispatchLine label="Ping" value="…" />
        <DispatchLine label="Port" value="8787 (shy)" />
      </div>
    );
  }

  if (variant.id === 'render') {
    return (
      <div className="space-y-3">
        <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">PAINT LOG</p>
        <DispatchLine label="Caught" value="yes, thankfully" />
        <DispatchLine label="Pretty" value="no" />
        <DispatchLine label="Fix" value="reload, then file a bug" />
      </div>
    );
  }

  return (
    <div className="space-y-2">
      <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">BINDER INDEX</p>
      <div className="kit-err__toc-line">
        <span>Quick start</span>
        <span>ok</span>
      </div>
      <div className="kit-err__toc-line">
        <span>Install</span>
        <span>ok</span>
      </div>
      <div className="kit-err__toc-line is-miss">
        <span>the page you typed</span>
        <span>gone</span>
      </div>
      <div className="kit-err__toc-line">
        <span>Changelog</span>
        <span>ok</span>
      </div>
    </div>
  );
}

export function DeskErrorPagePreview({
  variant,
  compact = false,
  onPrimary,
  onSecondary,
}: {
  variant: ErrorVariant;
  compact?: boolean;
  onPrimary?: () => void;
  onSecondary?: () => void;
}) {
  return (
    <div className={cn('kit-err', compact && 'is-compact')} data-tone={variant.tone} data-id={variant.id}>
    <Plate powerBeam={!compact} className="overflow-hidden bg-[color:var(--wt-bg1)]">
      <HazardTape />
      {!compact ? <span className="kit-err__ghost">{variant.code}</span> : null}

      <div
        className={cn(
          'relative grid gap-px bg-[color:var(--wt-line)]',
          compact ? '' : 'lg:grid-cols-[minmax(0,1.15fr)_minmax(16rem,0.7fr)]',
        )}
      >
        <div className={cn('relative space-y-4 bg-[color:var(--wt-bg1)]', compact ? 'p-4' : 'p-5 md:p-7')}>
          <div className="flex flex-wrap items-center gap-2">
            <span className="kit-err__stamp">
              <span className="kit-err__stamp-dot" aria-hidden />
              {variant.stamp}
            </span>
            {variant.incidentRef ? (
              <span className="font-mono text-[0.65rem] text-muted-foreground">{variant.incidentRef}</span>
            ) : null}
          </div>

          <div>
            <p className="kit-err__code">{variant.code}</p>
            <h3 className="kit-err__headline">{variant.headline}</h3>
          </div>

          <p className={cn('kit-err__detail', compact && 'text-xs')}>{variant.detail}</p>

          {variant.hint && !compact ? <p className="kit-err__hint">// {variant.hint}</p> : null}

          {variant.stack && !compact ? <pre className="kit-err__stack">{variant.stack}</pre> : null}

          {!compact ? (
            <div className="flex flex-wrap gap-2 pt-1">
              {variant.primaryAction ? (
                <Button type="button" size="sm" onClick={onPrimary}>
                  {variant.primaryAction}
                </Button>
              ) : null}
              {variant.secondaryAction ? (
                <MetaButton type="button" onClick={onSecondary}>
                  {variant.secondaryAction}
                </MetaButton>
              ) : null}
            </div>
          ) : null}
        </div>

        {!compact ? (
          <aside className="kit-err__rail">
            <Artifact variant={variant} />
            <div className="mt-auto space-y-3">
              <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">DISPATCH</p>
              <DispatchLine label="Verdict" value={variant.verdict} />
              <DispatchLine label="Do this" value={variant.recovery} />
              <p className="m-0 font-mono text-[0.62rem] leading-relaxed text-muted-foreground">{variant.footnote}</p>
            </div>
          </aside>
        ) : null}
      </div>
    </Plate>
    </div>
  );
}

export function KitErrorPagesGallery() {
  const { setPage } = useNav();
  const [copied, setCopied] = useState(false);
  const [loginHint, setLoginHint] = useState(false);
  const [activeId, setActiveId] = useState(ERROR_VARIANTS[0]!.id);
  const active = ERROR_VARIANTS.find((v) => v.id === activeId) ?? ERROR_VARIANTS[0]!;

  function handlePrimary(variant: ErrorVariant) {
    if (variant.id === '401') {
      setLoginHint(true);
      window.setTimeout(() => setLoginHint(false), 2800);
      return;
    }
    if (variant.id === '404' || variant.id === '403') setPage('overview');
    if (variant.id === 'wiki') setPage('docs');
    if (variant.id === '500' || variant.id === 'render') window.location.reload();
  }

  function handleSecondary(variant: ErrorVariant) {
    if (variant.id === '404' || variant.id === 'wiki' || variant.id === 'offline') {
      setPage('docs');
      return;
    }
    if (variant.id === '403') {
      setPage('overview');
      return;
    }
    if (variant.incidentRef) {
      void navigator.clipboard.writeText(variant.incidentRef).then(() => {
        setCopied(true);
        window.setTimeout(() => setCopied(false), 1600);
      });
    }
  }

  return (
    <div className="space-y-5">
      <p className="m-0 max-w-prose text-xs leading-relaxed text-muted-foreground">
        Fake disasters, real styling. These are not wired into routing yet. Click around, roast the copy, then we
        ship the ones that survive.
      </p>

      <div className="flex flex-wrap gap-1" role="tablist" aria-label="Error page variants">
        {ERROR_VARIANTS.map((v) => (
          <button
            key={v.id}
            type="button"
            role="tab"
            aria-selected={activeId === v.id}
            onClick={() => {
              setActiveId(v.id);
              setLoginHint(false);
            }}
            className={cn(
              'border px-3 py-1.5 font-heading text-xs transition-colors cursor-pointer',
              activeId === v.id
                ? 'border-foreground/30 bg-muted text-foreground'
                : 'border-border bg-card text-muted-foreground hover:text-foreground',
            )}
          >
            {v.label}
          </button>
        ))}
      </div>

      <div id="error-preview-stage">
        <DeskErrorPagePreview
          variant={active}
          onPrimary={() => handlePrimary(active)}
          onSecondary={() => handleSecondary(active)}
        />
        {copied ? (
          <p className="mt-2 font-mono text-[0.65rem] text-[color:var(--wt-ok)]">Copied. Flex on the bug report.</p>
        ) : null}
        {loginHint ? (
          <p className="mt-2 font-mono text-[0.65rem] text-[color:var(--wt-accent)]">
            Real desk: this is Sign in. Kit stays put so you can keep comparing 401 vs 403.
          </p>
        ) : null}
      </div>

      <div className="space-y-2">
        <p className="wt-meta m-0 text-[0.62rem] text-muted-foreground">THE WHOLE CRIME BOARD</p>
        <div className="grid gap-3 md:grid-cols-2 xl:grid-cols-3">
          {ERROR_VARIANTS.map((v) => (
            <button
              key={v.id}
              type="button"
              onClick={() => {
                setActiveId(v.id);
                document.getElementById('error-preview-stage')?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
              }}
              className="cursor-pointer text-left"
            >
              <DeskErrorPagePreview variant={v} compact />
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}

function InlinePattern({
  title,
  file,
  children,
}: {
  title: string;
  file: string;
  children: ReactNode;
}) {
  return (
    <div className="space-y-2">
      <div>
        <p className="m-0 font-heading text-sm font-bold text-foreground">{title}</p>
        <p className="m-0 font-mono text-[0.65rem] text-muted-foreground">{file}</p>
      </div>
      {children}
    </div>
  );
}

/** What ships today — inline not-found / error patterns for comparison. */
export function KitErrorInlineToday() {
  return (
    <div className="grid gap-6 lg:grid-cols-2">
      <InlinePattern title="Wiki miss (Docs, live)" file="components/Docs.tsx">
        <Plate powerBeam className="space-y-3 bg-[color:var(--wt-bg1)] p-6">
          <h2 className="font-heading text-xl font-bold text-foreground">Page not found</h2>
          <p className="font-mono text-xs text-muted-foreground">
            No guide matches <code className="text-foreground">not-a-real-page</code>.
          </p>
        </Plate>
      </InlinePattern>

      <InlinePattern title="Mod miss (Library, live)" file="features/mods/mod-project-page.tsx">
        <div className="space-y-3">
          <ErrorState title="Mod not found">
            That id is not in the current catalog. Go back to the library and pick another mod.
          </ErrorState>
          <Button type="button" size="sm" variant="outline">
            Back to Library
          </Button>
        </div>
      </InlinePattern>

      <div className="lg:col-span-2">
        <InlinePattern title="Render crash (today)" file="App.tsx · ErrorBoundary">
          <div className="border border-red-500/40 bg-red-500/10 p-6 font-mono text-xs text-red-400 space-y-3">
            <p className="m-0 font-bold text-sm text-red-300">[UI Render Exception]</p>
            <p className="m-0 font-sans text-muted-foreground">An unexpected rendering error occurred.</p>
            <pre className="m-0 overflow-x-auto border border-border bg-black/50 p-3 text-[0.7rem] whitespace-pre-wrap">
              {`TypeError: …\n    at Startup.tsx:89`}
            </pre>
            <Button type="button" size="sm" className="bg-red-500 text-white hover:bg-red-600">
              Reload Dashboard
            </Button>
          </div>
        </InlinePattern>
      </div>
    </div>
  );
}
