import { MetaButton } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import { Switch } from '@/components/ui/switch';
import { Plate } from '../Plate';
import { DeskModIcon } from './DeskModIcon';
import { DeskModSideCallout } from './DeskModSideCallout';
import { DeskModLinks } from './DeskModLinks';
import { DeskModDeps } from './DeskModDeps';
import { DeskModUpdateImpactSummary } from './DeskModUpdateImpactSummary';
import { ArrowLeft, ExternalLink } from 'lucide-react';
import { asArray, asRecord, bool, cn, str } from '@/lib/utils';
import { catalogJarRaw } from '@/features/mods/catalog-columns';
import { resolveNestedJars } from '@/features/mods/nested-jars';
import { projectIdMetaLine, projectJarMetaLine } from '@/features/mods/project-header-meta';
import { projectMainSections, projectRailCta } from '@/features/mods/project-layout';
import { sideBadgeSpecsForRow } from '@/features/mods/catalog';
import { modDisplayName, sideSummaryForMod } from '@/features/mods/side';
import type { BadgeMaps, CatalogRow } from '@/features/mods/types';
import { wtSeverityBadge, type WtSeverity } from '@/lib/desk-chrome';
import type { Tone } from '@/features/mods/types';

function toneToSeverity(tone: Tone): WtSeverity {
  if (tone === 'ok') return 'ok';
  if (tone === 'warn') return 'warn';
  if (tone === 'danger') return 'danger';
  if (tone === 'info') return 'info';
  return 'neutral';
}

/** @deprecated Prefer CatalogRow props — kept for any residual imports. */
export type DeskModDetail = {
  id: string;
  display_name: string;
  version?: string;
  jar?: string;
  disabled: boolean;
  modrinth_url?: string;
  author?: string;
  description?: string;
  side_label?: string;
  outdated: boolean;
};

export function ModDetailPage({
  mod,
  badgeMaps,
  factsMods,
  updateRow,
  showTechNames = false,
  onBack,
  onSelectMod,
  onOpenUpdateDetail,
  onOpenSwap,
  onOpenEnable,
  onOpenDisable,
  onOpenUndo,
  onOpenConfigs,
  onOpenQuarantine,
  mutateBusy,
  canMutate = true,
  canDisableMods = true,
  canEditConfigs = true,
  viewOnlyTitle,
}: {
  mod: CatalogRow;
  badgeMaps: BadgeMaps;
  factsMods: Record<string, unknown>[];
  updateRow?: Record<string, unknown> | null;
  showTechNames?: boolean;
  onBack: () => void;
  onSelectMod?: (id: string) => void;
  onOpenUpdateDetail?: (modId: string) => void;
  onOpenSwap?: () => void;
  onOpenEnable?: () => void;
  onOpenDisable?: () => void;
  onOpenUndo?: () => void;
  onOpenConfigs?: () => void;
  onOpenQuarantine?: () => void;
  mutateBusy?: boolean;
  canMutate?: boolean;
  canDisableMods?: boolean;
  canEditConfigs?: boolean;
  viewOnlyTitle?: string;
}) {
  const title = modDisplayName(mod, showTechNames);
  const jar = catalogJarRaw(mod);
  const jarLine = projectJarMetaLine(jar);
  const idLine = projectIdMetaLine({
    id: mod.id,
    version: str(mod.version) || null,
    modrinth_version_number: str(mod.modrinth_version_number) || null,
  });
  const author = str(mod.author) || undefined;
  const about =
    str(mod.modrinth_description) || str(mod.description) || undefined;
  const outdated = mod.modrinth_outdated === true || Boolean(updateRow);
  const disabled = mod.disabled === true;
  const nested = resolveNestedJars(mod, factsMods);
  const wr = asRecord(badgeMaps.worldRiskById.get(mod.id) ?? mod.world_risk);
  const highWorldRisk = str(wr.level).toLowerCase() === 'high' || bool(wr.high);
  const worldReasons = asArray<unknown>(wr.reasons).map(String).filter(Boolean);
  const sideSummary = sideSummaryForMod(mod, badgeMaps);
  const badges = sideBadgeSpecsForRow(mod, badgeMaps).filter((b) => b.key !== 'upd' || outdated);
  const sections = projectMainSections({
    hasUpdate: Boolean(updateRow),
    highWorldRisk,
    hasAbout: Boolean(about),
    hasNested: nested.length > 0,
  });
  const modrinthUrl =
    str(mod.modrinth_compatible_url) ||
    str(mod.modrinth_cta_url) ||
    str(mod.modrinth_url) ||
    '';
  const railCta = projectRailCta({
    outdated,
    hasUpdateRow: Boolean(updateRow),
    modId: mod.id,
    modrinthUrl,
  });

  const mutateDisabled = mutateBusy || !canMutate;
  const mutateTitle = !canMutate ? viewOnlyTitle : undefined;
  const disableDisabled = mutateBusy || !canDisableMods;
  const disableTitle = !canDisableMods ? viewOnlyTitle : undefined;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <MetaButton
          type="button"
          onClick={onBack}
          className="text-xs py-1.5 px-3 font-mono font-bold active:scale-[0.98]"
        >
          <ArrowLeft size={13} className="mr-1.5 inline text-primary" />
          Back to Installed Mods
        </MetaButton>

        <div className="flex flex-wrap items-center gap-2">
          {outdated ? (
            <Badge
              variant="outline"
              className="text-[0.68rem] font-mono font-bold px-2.5 py-1 rounded-none border-emerald-500/50 bg-emerald-500/15 text-emerald-400"
            >
              Update available
            </Badge>
          ) : null}

          <div className="flex items-center gap-2 font-mono text-xs text-[color:var(--wt-text-low)] border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] px-3 py-1">
            <span>Status:</span>
            <strong className={disabled ? 'text-zinc-400' : 'text-emerald-400'}>
              {disabled ? 'Disabled' : 'Active'}
            </strong>
            <Switch
              size="sm"
              checked={!disabled}
              disabled={disableDisabled}
              title={disableTitle}
              aria-label={disabled ? 'Enable mod' : 'Disable mod'}
              onCheckedChange={(next) => {
                if (next) {
                  if (disabled) onOpenEnable?.();
                } else if (!disabled) {
                  onOpenDisable?.();
                }
              }}
            />
          </div>
          {onOpenConfigs ? (
            <MetaButton
              type="button"
              disabled={!canEditConfigs}
              title={canEditConfigs ? undefined : viewOnlyTitle}
              onClick={onOpenConfigs}
              className="text-xs py-1 px-3 font-bold"
            >
              Config
            </MetaButton>
          ) : null}
          {outdated && onOpenSwap ? (
            <MetaButton
              type="button"
              disabled={mutateDisabled}
              title={mutateTitle}
              onClick={onOpenSwap}
              className="text-xs py-1 px-3 font-bold"
            >
              Apply update
            </MetaButton>
          ) : null}
          {onOpenUndo ? (
            <MetaButton
              type="button"
              disabled={mutateDisabled}
              title={mutateTitle}
              onClick={onOpenUndo}
              className="text-xs py-1 px-3 font-bold"
            >
              Undo last jar change
            </MetaButton>
          ) : null}
          {canMutate && onOpenQuarantine ? (
            <MetaButton
              type="button"
              disabled={mutateDisabled}
              title={mutateTitle}
              onClick={onOpenQuarantine}
              className="text-xs py-1 px-3 font-bold text-rose-400"
            >
              Quarantine jar
            </MetaButton>
          ) : null}
        </div>
      </div>

      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_minmax(16rem,20rem)] lg:items-start">
        <div className="space-y-4 min-w-0">
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] p-5 space-y-3">
            <div className="flex items-start gap-4">
              <DeskModIcon mod={mod} name={title} size={72} />
              <div className="min-w-0 space-y-1.5">
                <div className="flex items-center gap-2 flex-wrap">
                  <h1 className="text-xl font-heading font-black tracking-tight text-foreground m-0">
                    {title}
                  </h1>
                  {badges.map((b) => (
                    <Badge
                      key={b.key}
                      variant="outline"
                      className={cn(
                        'rounded-none font-mono text-[0.62rem] uppercase font-bold',
                        wtSeverityBadge(toneToSeverity(b.tone)),
                      )}
                    >
                      {b.label}
                    </Badge>
                  ))}
                  {disabled ? (
                    <Badge
                      variant="outline"
                      className="font-mono text-[0.62rem] uppercase font-bold border-zinc-700 bg-zinc-800 text-zinc-400 rounded-none"
                    >
                      Disabled on Disk (.disabled)
                    </Badge>
                  ) : null}
                </div>
                <p className="m-0 font-mono text-xs text-[color:var(--wt-text-low)]">{idLine}</p>
                {jarLine ? (
                  <p className="m-0 font-mono text-xs text-muted-foreground">
                    File: <code className="text-foreground">{jarLine}</code>
                  </p>
                ) : null}
                {author ? (
                  <p className="m-0 font-mono text-xs text-[color:var(--wt-text-low)]">
                    By <strong className="text-foreground">{author}</strong>
                  </p>
                ) : null}
              </div>
            </div>
          </Plate>

          {sections.map((section) => {
            if (section === 'update' && updateRow) {
              return (
                <DeskModUpdateImpactSummary
                  key="update"
                  row={updateRow}
                  factsMods={factsMods}
                />
              );
            }
            if (section === 'world_risk') {
              return (
                <Plate
                  key="world_risk"
                  className="space-y-2 border border-amber-500/40 bg-amber-500/10 p-4"
                >
                  <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-amber-400">
                    World risk
                  </h3>
                  <p className="m-0 font-mono text-xs text-foreground">
                    Disabling this jar may break the save (dimensions, data packs, or live namespaces).
                  </p>
                  {worldReasons.length ? (
                    <ul className="m-0 list-disc pl-4 font-mono text-xs text-muted-foreground space-y-1">
                      {worldReasons.map((r) => (
                        <li key={r}>{r}</li>
                      ))}
                    </ul>
                  ) : null}
                </Plate>
              );
            }
            if (section === 'about' && about) {
              return (
                <Plate key="about" className="space-y-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-4">
                  <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-[color:var(--wt-text-low)]">
                    About
                  </h3>
                  <p className="m-0 font-sans text-sm leading-relaxed text-muted-foreground whitespace-pre-wrap">
                    {about}
                  </p>
                </Plate>
              );
            }
            if (section === 'nested') {
              return (
                <Plate key="nested" className="space-y-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-4">
                  <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-[color:var(--wt-text-low)]">
                    Nested jars
                  </h3>
                  <ul className="m-0 divide-y divide-[color:var(--wt-line)] border border-[color:var(--wt-line)]">
                    {nested.map((n, i) => {
                      const id = str(n.id || n.mod_id) || String(i);
                      const name = str(n.display_name) || id;
                      const version = str(n.version);
                      const path = str(n.nested_path);
                      return (
                        <li key={id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 font-mono text-xs">
                          <span className="font-bold text-foreground">{name}</span>
                          <span className="text-muted-foreground">
                            {version ? `${version}` : ''}
                            {path ? `${version ? ' · ' : ''}${path}` : ''}
                          </span>
                        </li>
                      );
                    })}
                  </ul>
                </Plate>
              );
            }
            if (section === 'deps') {
              return (
                <DeskModDeps
                  key="deps"
                  modId={mod.id}
                  factsMods={factsMods}
                  onSelectMod={onSelectMod}
                />
              );
            }
            return null;
          })}
        </div>

        <aside className="space-y-3 lg:sticky lg:top-0">
          <Plate className="space-y-3 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-4">
            <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-[color:var(--wt-text-low)]">
              Links
            </h3>
            <DeskModLinks mod={mod} layout="stack" />
            {railCta.kind === 'update_detail' && onOpenUpdateDetail ? (
              <MetaButton
                type="button"
                onClick={() => onOpenUpdateDetail(railCta.modId)}
                className="w-full text-xs py-2 px-3 font-bold"
              >
                View update details
              </MetaButton>
            ) : null}
            {railCta.kind === 'update_detail' && !onOpenUpdateDetail && railCta.modId && modrinthUrl ? (
              <a
                href={modrinthUrl}
                target="_blank"
                rel="noreferrer"
                className="inline-flex w-full items-center justify-center gap-1.5 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-3 py-2 font-mono text-xs text-primary hover:text-foreground"
              >
                Open on Modrinth <ExternalLink size={11} />
              </a>
            ) : null}
            {railCta.kind === 'modrinth' ? (
              <a
                href={railCta.url}
                target="_blank"
                rel="noreferrer"
                className="inline-flex w-full items-center justify-center gap-1.5 border border-primary/40 bg-primary/10 px-3 py-2 font-mono text-xs font-bold text-primary hover:bg-primary/15"
              >
                Open on Modrinth <ExternalLink size={11} />
              </a>
            ) : null}
          </Plate>
          <DeskModSideCallout summary={sideSummary} />
        </aside>
      </div>
    </div>
  );
}
