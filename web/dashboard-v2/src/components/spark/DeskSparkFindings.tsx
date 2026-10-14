import AnimatedList from '@/components/animated-list/AnimatedList';
import { StatusPill } from '@/components/patterns/DeskPatterns';
import { MetaButton } from '@/components/ui/desk';
import { cn } from '@/lib/utils';
import { useNav } from '../../nav';
import {
  array,
  findings,
  record,
  text,
  type UnknownRecord,
} from '@/features/spark/model';
import {
  confidenceLabel,
  findingListEntries,
  isAttentionSeverity,
  isInternalEvidencePath,
  severityLabel,
  severityTone,
  sourceIdFromFinding,
} from '@/features/spark/desk-spark-jobs';
import type { Tone } from '../../fixtures';
import { DeskSparkFrame } from './DeskSparkFrame';

function pillTone(tone: ReturnType<typeof severityTone>): Tone {
  if (tone === 'neutral') return 'default';
  return tone;
}

export function DeskSparkFindings({
  profile,
  selectedPath,
  findingParam,
  setRoute,
}: {
  profile: UnknownRecord;
  selectedPath: string;
  findingParam: string | undefined;
  setRoute: ReturnType<typeof useNav>['setRoute'];
}) {
  const rows = findings(profile);
  const attentionRows = rows.filter((row) => isAttentionSeverity(row.severity));
  const selectedId =
    (findingParam && rows.some((row) => row.id === findingParam) ? findingParam : '')
    || attentionRows[0]?.id
    || rows[0]?.id
    || '';
  const selected = rows.find((row) => row.id === selectedId);

  const selectFinding = (id: string) => {
    setRoute({ tab: 'spark', profile: selectedPath, view: 'findings', finding: id }, true);
  };

  const recommendations = array<UnknownRecord>(
    profile.recommendations ?? record(profile.analysis).recommendations,
  ).slice(0, 4);

  if (!rows.length) {
    return (
      <DeskSparkFrame
        eyebrow="Findings"
        title="No findings yet"
        summary="The profile loaded, but this capture didn’t include findings."
        main={<p className="m-0 font-mono text-xs text-muted-foreground">Nothing to rank.</p>}
      />
    );
  }

  const listEntries = findingListEntries(rows);
  const selectedListIndex = listEntries.findIndex(
    (entry) => entry.kind === 'finding' && entry.id === selected?.id,
  );
  const sourceId = selected ? sourceIdFromFinding(selected.id) : '';

  const detail = selected ? (
    <div>
      <div className="flex flex-wrap items-start justify-between gap-2">
        <h3 className="m-0 min-w-0 flex-1 font-heading text-sm font-bold text-foreground">
          {selected.title}
        </h3>
        <div className="flex flex-wrap items-center gap-2">
          <StatusPill tone={pillTone(severityTone(selected.severity))}>
            {severityLabel(selected.severity)}
          </StatusPill>
          <span className="font-mono text-[10px] text-muted-foreground">
            {confidenceLabel(selected.confidence)}
          </span>
        </div>
      </div>
      <p className="m-0 mt-3 font-mono text-xs leading-relaxed text-muted-foreground">
        {selected.detail}
      </p>

      {selected.evidence.length ? (
        <div className="mt-4">
          <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
            Evidence
          </p>
          <div className="mt-2 flex flex-col gap-2">
            {selected.evidence.map((item) =>
              item.value ? (
                <div key={item.raw || `${item.label}:${item.value}`}>
                  <p className="m-0 font-mono text-[10px] uppercase text-muted-foreground">
                    {item.label}
                  </p>
                  <p className="m-0 mt-1 font-mono text-xs text-foreground">
                    {item.value}
                    {item.unit ? (
                      <span className="text-muted-foreground"> {item.unit}</span>
                    ) : null}
                  </p>
                  {item.path && !isInternalEvidencePath(item.path) ? (
                    <p
                      className="m-0 mt-1 truncate font-mono text-[10px] text-muted-foreground"
                      title={item.path}
                    >
                      {item.path}
                    </p>
                  ) : null}
                </div>
              ) : (
                <div
                  key={item.raw || item.label}
                  className="font-mono text-xs text-muted-foreground"
                >
                  {item.raw || item.label}
                </div>
              ),
            )}
          </div>
        </div>
      ) : null}

      {selected.caveats.length ? (
        <div className="mt-4">
          <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
            Keep in mind
          </p>
          <ul className="m-0 mt-2 list-none space-y-2 p-0">
            {selected.caveats.map((caveat) => (
              <li key={caveat} className="font-mono text-xs text-muted-foreground">
                {caveat}
              </li>
            ))}
          </ul>
        </div>
      ) : null}

      {sourceId || selected.id.startsWith('spark.entity.') ? (
        <div className="mt-4 flex flex-wrap gap-2">
          {sourceId ? (
            <MetaButton
              type="button"
              className="text-xs"
              onClick={() =>
                setRoute({
                  tab: 'spark',
                  profile: selectedPath,
                  view: 'calls',
                  source: sourceId,
                  finding: undefined,
                })
              }
            >
              Open call paths
            </MetaButton>
          ) : null}
          {selected.id.startsWith('spark.entity.') ? (
            <MetaButton
              type="button"
              className="text-xs"
              onClick={() =>
                setRoute({
                  tab: 'spark',
                  profile: selectedPath,
                  view: 'world',
                  finding: undefined,
                  source: undefined,
                })
              }
            >
              Open World view
            </MetaButton>
          ) : null}
        </div>
      ) : null}
    </div>
  ) : null;

  const nextSteps = (
    <div className="flex flex-col gap-3">
      <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
        What to try next
      </p>
      {recommendations.map((row, index) => {
        const category = text(row.category, 'next');
        const why = text(row.why);
        const modId = text(row.mod_id);
        const relatedFinding = text(row.related_finding_id);
        const actions = array<unknown>(row.actions ?? row.reversible_actions);
        const isPrimary = index === 0;
        const showWorld =
          category === 'entities' || relatedFinding.startsWith('spark.entity.');
        const showCalls = category === 'mod' && Boolean(modId);
        const showRelated =
          Boolean(relatedFinding) && rows.some((finding) => finding.id === relatedFinding);

        return (
          <div
            key={`${text(row.id, text(row.title))}:${index}`}
            className="bg-[color:var(--wt-bg0)] px-3 py-2"
          >
            <div className="flex flex-wrap items-center gap-2">
              <span className="font-mono text-xs font-semibold text-foreground">{index + 1}</span>
              <StatusPill tone="default">{category}</StatusPill>
              {isPrimary ? (
                <span className="font-mono text-[10px] uppercase tracking-wide text-primary">
                  Start here
                </span>
              ) : null}
            </div>
            <h3 className="m-0 mt-2 font-heading text-sm font-bold text-foreground">
              {text(row.title)}
            </h3>
            <p className="m-0 mt-2 font-mono text-xs leading-relaxed text-muted-foreground">
              {text(row.detail)}
            </p>
            {why ? (
              <p className="m-0 mt-3 font-mono text-xs leading-relaxed text-foreground">
                <span className="mr-2 font-mono text-[10px] uppercase text-muted-foreground">
                  Why this
                </span>
                {why}
              </p>
            ) : null}
            {actions.length ? (
              <ol className="m-0 mt-3 list-decimal space-y-1 pl-5 font-mono text-xs text-muted-foreground">
                {actions.map((action) => (
                  <li key={text(action)}>{text(action)}</li>
                ))}
              </ol>
            ) : null}
            {showWorld || showCalls || showRelated ? (
              <div className="mt-3 flex flex-wrap gap-2">
                {showWorld ? (
                  <MetaButton
                    type="button"
                    className="text-xs"
                    onClick={() =>
                      setRoute({
                        tab: 'spark',
                        profile: selectedPath,
                        view: 'world',
                        finding: undefined,
                        source: undefined,
                      })
                    }
                  >
                    Open World view
                  </MetaButton>
                ) : null}
                {showCalls ? (
                  <MetaButton
                    type="button"
                    className="text-xs"
                    onClick={() =>
                      setRoute({
                        tab: 'spark',
                        profile: selectedPath,
                        view: 'calls',
                        source: modId,
                        finding: undefined,
                      })
                    }
                  >
                    Jump to {modId}
                  </MetaButton>
                ) : null}
                {showRelated ? (
                  <MetaButton
                    type="button"
                    className="text-xs"
                    onClick={() => selectFinding(relatedFinding)}
                  >
                    Related finding
                  </MetaButton>
                ) : null}
              </div>
            ) : null}
          </div>
        );
      })}
    </div>
  );

  return (
    <DeskSparkFrame
      eyebrow="Findings"
      title="Findings"
      status={
        <span className="font-mono text-[10px] uppercase text-muted-foreground">{rows.length}</span>
      }
      summary="Most important first. Hard numbers (TPS, entities) beat guesswork from stack samples."
      main={
        <div className="flex min-h-0 h-full flex-col">
          <AnimatedList
            className={cn(
              'h-full',
              '[&_.scroll-list]:max-h-none [&_.scroll-list]:h-full',
              '[&_.animated-list__item-wrap]:mb-0',
              '[&_.animated-list__item]:rounded-none',
              '[&_.animated-list__item.is-selectable]:border-0 [&_.animated-list__item.is-selectable]:rounded-none [&_.animated-list__item.is-selectable]:bg-transparent [&_.animated-list__item.is-selectable]:shadow-none',
              '[&_.animated-list__item.is-selectable:hover]:border-0 [&_.animated-list__item.is-selectable:hover]:bg-[color:var(--wt-bg0)] [&_.animated-list__item.is-selectable:hover]:shadow-none',
              '[&_.animated-list__item.is-selected]:border-0 [&_.animated-list__item.is-selected]:bg-transparent [&_.animated-list__item.is-selected]:shadow-none',
            )}
            items={listEntries}
            getKey={(entry) => entry.id}
            selectedIndex={selectedListIndex}
            isSelectable={(entry) => entry.kind === 'finding'}
            onItemSelect={(entry) => {
              if (entry.kind === 'finding') selectFinding(entry.finding.id);
            }}
            showGradients={false}
            enableArrowNavigation
            displayScrollbar
            renderItem={(entry, _index, rowSelected) => {
              if (entry.kind === 'group') {
                return (
                  <p className="m-0 px-2 py-1 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                    {entry.label}
                  </p>
                );
              }
              return (
                <div
                  className={cn(
                    'flex flex-col gap-1 px-3 py-2',
                    rowSelected && 'bg-[color:var(--wt-bg0)] border-l-2 border-foreground',
                  )}
                >
                  <div className="flex min-w-0 items-start gap-2">
                    <span className="shrink-0 font-mono text-[10px] text-muted-foreground">
                      {entry.rank}
                    </span>
                    <span className="min-w-0 flex-1 truncate font-mono text-xs font-medium text-foreground">
                      {entry.finding.title}
                    </span>
                  </div>
                  <div className="flex flex-wrap items-center gap-2 pl-5">
                    <StatusPill tone={pillTone(severityTone(entry.finding.severity))}>
                      {severityLabel(entry.finding.severity)}
                    </StatusPill>
                    <span className="font-mono text-[10px] text-muted-foreground">
                      {confidenceLabel(entry.finding.confidence)}
                    </span>
                  </div>
                </div>
              );
            }}
          />
        </div>
      }
      aside={
        <>
          {selected ? detail : null}
          {recommendations.length ? nextSteps : null}
        </>
      }
    />
  );
}
