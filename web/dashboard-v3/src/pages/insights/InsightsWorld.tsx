import { Link } from 'wouter';
import { SegmentBar } from '../../kit/charts/boardCharts';
import { EmptyState } from '../../kit/States';
import { Card, KpiBand, WordTag } from './Card';
import type { InsightsViewModel } from './view';

type Props = {
  model: InsightsViewModel['world'];
  onSelectDim: (id: string) => void;
  worldQuery: string;
  onWorldQueryChange: (q: string) => void;
};

/** Insights World tab: dimensions, entities and why chunks are loaded. Disk and folders live on the Storage page. */
export function InsightsWorld({ model, onSelectDim, worldQuery, onWorldQueryChange }: Props) {
  const { chunkTickets, compare } = model;
  const entMax = Math.max(1, ...model.entityTypes.map((t) => t.count));

  return (
    <div className="in-stack">
      {model.dimensions.length > 0 ? (
        <div className="in-chips" role="group" aria-label="Dimension">
          {model.dimensions.map((d) => (
            <button key={d.id} type="button" className="in-chip" aria-pressed={model.selectedDim?.id === d.id} onClick={() => onSelectDim(d.id)}>
              <span>{d.label}</span>
              <span className="in-chip-n">{`${(d.entities ?? 0).toLocaleString('en-US')} entities`}</span>
            </button>
          ))}
        </div>
      ) : null}

      {model.classifiers.map((c) => (
        <section key={`${c.kind}-${c.dimension}`} className="in-alert" aria-label="Flagged in this dimension">
          <WordTag tone="needs">{c.kind.replace(/_/g, ' ')}</WordTag>
          <div className="in-alert-text">
            <strong>{c.headline}</strong>
            <span className="in-mute">{c.detail}</span>
          </div>
          <Link href={c.href} className="k-btn k-btn-ghost k-btn-small">
            {c.linkLabel}
          </Link>
        </section>
      ))}

      <KpiBand items={model.worldKpis} size="small" label="World pressure summary" />

      <div className="in-grid-2">
        <Card title="Entities now against a normal day" note={compare.ready ? 'All dimensions, last 7 days' : undefined}>
          {!compare.ready ? (
            <p className="in-note-line">{compare.waitText}</p>
          ) : (
            <>
              <p className="in-head-line">{compare.headline}</p>
              <ul className="in-cmp" aria-label="Entities across all dimensions">
                {compare.rows.map((r) => (
                  <li key={r.id} aria-label={`${r.label}: ${r.valueText}`}>
                    <span>
                      <span className={r.isNow ? 'in-strong' : undefined}>{r.label}</span>
                      <span className="in-facts">{r.sub}</span>
                    </span>
                    <span className="in-cmp-track" aria-hidden="true">
                      <span className="in-cmp-fill" style={{ width: `${r.barPct}%` }}>
                        {r.itemsPct ? <span className="in-cmp-items" style={{ width: `${Math.min(100, (r.itemsPct / Math.max(1, r.barPct)) * 100)}%` }} /> : null}
                      </span>
                    </span>
                    <span className={`in-mono in-right${r.isNow ? '' : ' in-mute'}`} aria-hidden="true">{r.valueText}</span>
                  </li>
                ))}
              </ul>
              <p aria-hidden="true" className="in-legend-line">
                {compare.rows.some((r) => r.itemsPct) ? <span><i className="in-sw in-sw-amber" />Dropped items</span> : null}
                <span>{`Scale 0 to ${compare.scaleMax.toLocaleString('en-US')} entities`}</span>
              </p>
            </>
          )}
        </Card>

        <Card title="Why chunks are loaded" note="Near players, spawn, or forced">
          {!chunkTickets.hasData ? (
            <EmptyState title="No chunk load breakdown yet" />
          ) : (
            <>
              <p className="in-head-line">{chunkTickets.note}</p>
              <SegmentBar
                unit=""
                aria={chunkTickets.note}
                segments={[
                  { id: 'dyn', label: 'Near players', value: chunkTickets.dynamic, tone: 'ink' },
                  { id: 'spawn', label: 'Spawn area', value: chunkTickets.spawn, tone: 'faint' },
                  { id: 'forced', label: 'Forced by commands', value: chunkTickets.forced, tone: 'wash-disk-other' },
                  { id: 'mod', label: 'Forced by mods', value: chunkTickets.modForced, tone: 'ch-sand' },
                ]}
              />
            </>
          )}
        </Card>
      </div>

      <Card title={`Entities in ${model.selectedDim?.label ?? 'the world'}`} note={`Last count: ${model.censusAtLabel}`}>
        <label className="in-find">
          <span className="sr-only">Find an entity type</span>
          <input type="search" className="in-input" value={worldQuery} onChange={(e) => onWorldQueryChange(e.target.value)} placeholder="Find a type, like zombie" />
        </label>
        {model.entityTypes.length === 0 ? (
          <p className="in-note-line">No entity type matches that.</p>
        ) : (
          <ul className="in-types">
            {model.entityTypes.map((t) => (
              <li key={t.type}>
                <span>
                  <span className="in-block">{t.name}</span>
                  <span className="in-facts">{t.type}</span>
                </span>
                <span className="in-types-track" aria-hidden="true">
                  <span style={{ width: `${Math.max(2, Math.round((t.count / entMax) * 100))}%` }} />
                </span>
                <span className="in-mono in-right">{t.count.toLocaleString('en-US')}</span>
                <span className="in-mono in-right in-mute">{`${t.sharePct.toFixed(1)}%`}</span>
              </li>
            ))}
          </ul>
        )}
      </Card>

      <p className="in-note-line">{`Counted about every 30 seconds, last at ${model.censusAtLabel}.`}</p>
    </div>
  );
}
