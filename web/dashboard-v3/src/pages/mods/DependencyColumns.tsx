import { useState } from 'react';
import { Button } from '../../kit/Button';
import { Tag } from '../../kit/Tag';
import { ModIcon } from './ModIcon';
import { iconLetter } from './icon';
import { buildDependencyLists, depStateTone, depStateWord, type DepRow } from './dependencyLists';
import type { DepRelationRow } from './detailView';
import './mods-dependencies.css';

export type DependencyColumnsProps = {
  modName: string;
  needs: readonly DepRow[];
  neededBy: readonly DepRow[];
  /** Mods marked incompatible ("Doesn't work with"). */
  incompatible?: readonly DepRelationRow[];
  /** Mods marked discouraged ("Works badly with"). */
  discouraged?: readonly DepRelationRow[];
  /** Mod ids that have a page of their own. Others show as plain text. */
  openable?: ReadonlySet<string>;
  onOpenMod?: (modId: string) => void;
  /** Column titles. The detail page says "Needs" and "Needed by"; Updates words them for the swap. */
  needsTitle?: string;
  neededByTitle?: string;
  /** Hide the one line on top, for callers that already say it. */
  hideHeadline?: boolean;
  emptyNeeds?: string;
  emptyNeededBy?: string;
  /** Show every row at full height with the find box. The lists scroll inside their column (the Dependencies tab). */
  full?: boolean;
};

function Row({ row, openable, onOpenMod }: { row: DepRow; openable?: ReadonlySet<string>; onOpenMod?: (id: string) => void }) {
  const canOpen = Boolean(onOpenMod) && (openable ? openable.has(row.id) : true);
  const badge = row.badge ?? (row.state ? { label: depStateWord(row.state), tone: depStateTone(row.state) } : null);
  return (
    <li className="md-deps-row">
      {row.iconUrl ? (
        <ModIcon mod={{ id: row.id, displayName: row.name, modrinthIconUrl: row.iconUrl }} size={20} />
      ) : (
        <span className="md-icon md-icon-fallback" style={{ width: 20, height: 20 }} aria-hidden="true">
          {iconLetter(row.name)}
        </span>
      )}
      {canOpen ? (
        <button type="button" className="md-deps-name md-deps-name-btn" onClick={() => onOpenMod?.(row.id)} aria-label={`Open ${row.name}`}>
          {row.name}
        </button>
      ) : (
        <span className="md-deps-name">{row.name}</span>
      )}
      {row.version ? <span className="md-mono md-deps-ver">{row.version}</span> : null}
      <span className="md-deps-tags">
        <Tag tone={row.required ? 'ink' : 'neutral'}>{row.required ? 'Required' : 'Optional'}</Tag>
        {badge ? <Tag tone={badge.tone}>{badge.label}</Tag> : null}
      </span>
    </li>
  );
}

function RelationSection({
  title,
  rows,
  installedTone,
  openable,
  onOpenMod,
}: {
  title: string;
  rows: readonly DepRelationRow[];
  installedTone: 'serious' | 'needs';
  openable?: ReadonlySet<string>;
  onOpenMod?: (id: string) => void;
}) {
  if (rows.length === 0) return null;
  return (
    <section aria-label={title} className="md-deps-relation-section">
      <h3 className="md-deps-head">
        {title} ({rows.length})
      </h3>
      <ul className="md-deps-list">
        {rows.map((row) => {
          const canOpen = Boolean(onOpenMod) && (openable ? openable.has(row.id) : true);
          return (
            <li key={row.id} className="md-deps-row">
              {canOpen ? (
                <button type="button" className="md-deps-name md-deps-name-btn" onClick={() => onOpenMod?.(row.id)} aria-label={`Open ${row.name}`}>
                  {row.name}
                </button>
              ) : (
                <span className="md-deps-name">{row.name}</span>
              )}
              {row.version ? <span className="md-mono md-deps-ver">{row.version}</span> : null}
              {row.installed ? (
                <span className="md-deps-tags">
                  <Tag tone={installedTone}>Installed</Tag>
                </span>
              ) : null}
            </li>
          );
        })}
      </ul>
    </section>
  );
}

/** Two short lists, capped at 8 each, shared by the detail page and the Updates rows. */
export function DependencyColumns(props: DependencyColumnsProps) {
  const { modName, needs, neededBy, incompatible = [], discouraged = [], openable, onOpenMod } = props;
  const [expandedState, setExpanded] = useState(false);
  const expanded = props.full ? true : expandedState;
  const [query, setQuery] = useState('');
  const v = buildDependencyLists({ modName, needs, neededBy, query, expanded });
  const needsTitle = props.needsTitle ?? 'Needs';
  const neededByTitle = props.neededByTitle ?? 'Needed by';
  const hidden = v.hiddenNeeds + v.hiddenNeededBy;

  return (
    <div className={props.full ? 'md-deps md-deps-full' : 'md-deps'}>
      {props.hideHeadline ? null : <p className="md-deps-headline">{v.headline}</p>}
      {v.showSearch ? (
        <label className="md-deps-search">
          <span className="sr-only">Search these lists</span>
          <input
            type="search"
            className="md-input md-input-search"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Find a mod in these lists"
          />
        </label>
      ) : null}
      <div className="md-deps-cols">
        <section aria-label={needsTitle}>
          <h3 className="md-deps-head">
            {needsTitle} ({needs.length})
          </h3>
          {v.needs.length === 0 ? (
            <p className="md-deps-none">{query ? 'No match.' : (props.emptyNeeds ?? 'Needs no other mod.')}</p>
          ) : (
            <ul className="md-deps-list">
              {v.needs.map((r) => (
                <Row key={r.id} row={r} openable={openable} onOpenMod={onOpenMod} />
              ))}
            </ul>
          )}
        </section>
        <section aria-label={neededByTitle}>
          <h3 className="md-deps-head">
            {neededByTitle} ({neededBy.length})
          </h3>
          {v.neededBy.length === 0 ? (
            <p className="md-deps-none">{query ? 'No match.' : (props.emptyNeededBy ?? 'No other mod needs it.')}</p>
          ) : (
            <ul className="md-deps-list">
              {v.neededBy.map((r) => (
                <Row key={r.id} row={r} openable={openable} onOpenMod={onOpenMod} />
              ))}
            </ul>
          )}
        </section>
      </div>
      {props.full ? null : hidden > 0 ? (
        <Button kind="ghost" small onClick={() => setExpanded(true)}>
          {`Show all ${Math.max(needs.length, neededBy.length)}`}
        </Button>
      ) : expanded && Math.max(needs.length, neededBy.length) > 8 ? (
        <Button kind="ghost" small onClick={() => setExpanded(false)}>
          Show fewer
        </Button>
      ) : null}
      {incompatible.length > 0 || discouraged.length > 0 ? (
        <div className="md-deps-relations">
          <RelationSection title="Doesn't work with" rows={incompatible} installedTone="serious" openable={openable} onOpenMod={onOpenMod} />
          <RelationSection title="Works badly with" rows={discouraged} installedTone="needs" openable={openable} onOpenMod={onOpenMod} />
        </div>
      ) : null}
    </div>
  );
}
