import { ArrowLeft, ExternalLink } from 'lucide-react';
import { Badge } from '@/components/ui/badge';
import { MetaButton } from '@/components/ui/desk';
import { Plate } from '../Plate';
import { DeskModIcon } from './DeskModIcon';
import { DeskModLinks } from './DeskModLinks';
import { DeskModSideCallout } from './DeskModSideCallout';
import { DeskModUpdateImpactSummary } from './DeskModUpdateImpactSummary';
import { catalogJarRaw } from '@/features/mods/catalog-columns';
import { normalizeChangelogMarkdown } from '@/features/mods/changelog-format';
import { projectIdMetaLine, projectJarMetaLine } from '@/features/mods/project-header-meta';
import { modDisplayName, sideSummaryForMod } from '@/features/mods/side';
import { updateDetailRelatedTarget } from '@/features/mods/update-detail-nav';
import { updatesModrinthUrl, updatesVersionSides } from '@/features/mods/updates-catalog-columns';
import { renderMarkdown } from '@/wiki/render';
import type { BadgeMaps, CatalogRow } from '@/features/mods/types';
import { wtSeverityBadge } from '@/lib/desk-chrome';
import { cn, str } from '@/lib/utils';

export function DeskModUpdateDetail({
  mod,
  badgeMaps,
  factsMods,
  updateRow,
  updateModIds,
  showTechNames = false,
  onBack,
  onOpenProject,
  onSelectRelated,
  onOpenSwap,
  onOpenUndo,
  mutateBusy,
  canMutate = true,
  viewOnlyTitle,
}: {
  mod: CatalogRow;
  badgeMaps: BadgeMaps;
  factsMods: Record<string, unknown>[];
  updateRow?: Record<string, unknown> | null;
  updateModIds: Set<string>;
  showTechNames?: boolean;
  onBack: () => void;
  onOpenProject: (id: string) => void;
  onSelectRelated: (view: 'mods' | 'updates', modId: string) => void;
  onOpenSwap?: () => void;
  onOpenUndo?: () => void;
  mutateBusy?: boolean;
  canMutate?: boolean;
  viewOnlyTitle?: string;
}) {
  const name = modDisplayName(mod, showTechNames);
  const jar = catalogJarRaw(mod);
  const idMeta = projectIdMetaLine(mod);
  const jarMeta = projectJarMetaLine(jar);
  const side = sideSummaryForMod(mod, badgeMaps);
  const sides = updatesVersionSides(updateRow);
  const currentVersion = sides.current || str(mod.version) || '—';
  const latestVersion = sides.latest || '—';
  const changelog = normalizeChangelogMarkdown(
    str(updateRow?.changelog) || str(mod.modrinth_compatible_changelog) || '',
  );
  const modrinthUrl = updatesModrinthUrl(updateRow, {
    modrinth_compatible_url: str(mod.modrinth_compatible_url) || undefined,
    modrinth_cta_url: str(mod.modrinth_cta_url) || undefined,
  });
  const outdated = !!updateRow || mod.modrinth_outdated === true;
  const mutateDisabled = !canMutate || mutateBusy;

  function selectRelated(id: string) {
    const target = updateDetailRelatedTarget(id, updateModIds);
    onSelectRelated(target.view === 'overview' ? 'mods' : 'updates', target.mod);
  }

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <MetaButton type="button" onClick={onBack} className="text-xs py-1 px-3 font-bold">
          <ArrowLeft size={12} className="inline mr-1" />
          Back to updates
        </MetaButton>
        <div className="flex flex-wrap items-center gap-2">
          {outdated && onOpenSwap ? (
            <MetaButton
              type="button"
              disabled={mutateDisabled}
              title={canMutate ? undefined : viewOnlyTitle}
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
              title={canMutate ? undefined : viewOnlyTitle}
              onClick={onOpenUndo}
              className="text-xs py-1 px-3 font-bold"
            >
              Undo last jar change
            </MetaButton>
          ) : null}
        </div>
      </div>

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] p-5 space-y-4">
        <div className="flex flex-col gap-4 lg:flex-row lg:items-start lg:justify-between">
          <div className="flex items-start gap-4 min-w-0">
            <DeskModIcon mod={mod} name={name} size={72} />
            <div className="min-w-0 space-y-1">
              <div className="flex items-center gap-2 flex-wrap">
                <h1 className="text-xl font-heading font-black tracking-tight text-foreground m-0">{name}</h1>
                {outdated ? (
                  <Badge
                    variant="outline"
                    className={cn('rounded-none text-[0.62rem] uppercase font-bold', wtSeverityBadge('warn'))}
                  >
                    Update available
                  </Badge>
                ) : null}
              </div>
              {idMeta ? <p className="m-0 font-mono text-xs text-muted-foreground">{idMeta}</p> : null}
              {jarMeta ? <p className="m-0 font-mono text-xs text-[color:var(--wt-text-low)]">{jarMeta}</p> : null}
            </div>
          </div>
          <div className="flex items-stretch gap-2 shrink-0">
            <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-3 py-2 min-w-[7rem]">
              <p className="m-0 font-mono text-[0.62rem] uppercase font-bold text-[color:var(--wt-text-low)]">
                Installed
              </p>
              <p className="m-0 mt-0.5 font-mono text-sm font-bold text-foreground">{currentVersion}</p>
            </div>
            <span className="self-center font-mono text-muted-foreground" aria-hidden>
              →
            </span>
            <div className="border border-primary/40 bg-primary/10 px-3 py-2 min-w-[7rem]">
              <p className="m-0 font-mono text-[0.62rem] uppercase font-bold text-primary">Latest compatible</p>
              <p className="m-0 mt-0.5 font-mono text-sm font-bold text-foreground">{latestVersion}</p>
            </div>
          </div>
        </div>
      </Plate>

      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_minmax(16rem,20rem)] lg:items-start">
        <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] p-5 space-y-3">
          <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-[color:var(--wt-text-low)]">
            Changelog
          </h3>
          {changelog ? (
            <div className="font-sans text-sm leading-relaxed text-foreground [&_h4]:mt-3 [&_h4]:mb-1 [&_h4]:font-heading [&_h4]:text-sm [&_ul]:my-2 [&_ul]:list-disc [&_ul]:pl-5 [&_li]:my-0.5 [&_p]:my-1.5">
              {renderMarkdown(changelog)}
            </div>
          ) : (
            <p className="m-0 font-mono text-xs text-muted-foreground">
              No changelog cached for this update yet. Run a Modrinth scan to pull notes from the
              latest compatible build
              {modrinthUrl ? ', or open the update on Modrinth.' : '.'}
            </p>
          )}
        </Plate>

        <aside className="space-y-3 lg:sticky lg:top-0">
          <Plate className="space-y-3 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-4">
            <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-[color:var(--wt-text-low)]">
              Links
            </h3>
            <DeskModLinks mod={mod} layout="stack" />
            {modrinthUrl ? (
              <a
                href={modrinthUrl}
                target="_blank"
                rel="noreferrer"
                className="inline-flex w-full items-center justify-center gap-1.5 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-3 py-2 font-mono text-xs text-primary hover:text-foreground"
              >
                Open on Modrinth <ExternalLink size={11} />
              </a>
            ) : null}
            <MetaButton
              type="button"
              onClick={() => onOpenProject(mod.id)}
              className="w-full text-xs py-2 px-3 font-bold"
            >
              Open full mod page
            </MetaButton>
          </Plate>
          {updateRow ? (
            <DeskModUpdateImpactSummary
              row={updateRow}
              factsMods={factsMods}
              onSelectMod={selectRelated}
            />
          ) : (
            <Plate className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-4">
              <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-[color:var(--wt-text-low)]">
                Update impact
              </h3>
              <p className="m-0 mt-2 font-mono text-xs text-muted-foreground">
                No Modrinth update impact is available for this mod in the current scan.
              </p>
            </Plate>
          )}
          <DeskModSideCallout summary={side} />
        </aside>
      </div>
    </div>
  );
}
