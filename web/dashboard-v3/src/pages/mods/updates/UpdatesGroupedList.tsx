import { useId, useState } from 'react';
import { Tag } from '../../../kit/Tag';
import { isPendingUpdate } from '../pendingRestart';
import { ModIcon } from '../ModIcon';
import { buildGroupedUpdateDisplay, type UpdateDisplayEntry } from '../updatesView';
import type { ModUpdateCard } from '../view';
import { UpdateOpenRow } from './UpdateOpenRow';
import { UpdateTick, UpdateVersions, VerdictTag, type UpdatesListProps } from './UpdateParts';
import type { UpdatePicks } from './useUpdatePicks';

/** Preview only: `?upd=<mod id>` opens that row on load, so a screenshot can show it. */
function openedInPreview(modId: string): boolean {
  if (!import.meta.env?.DEV || typeof window === 'undefined') return false;
  return new URLSearchParams(window.location.search).get('upd') === modId;
}

function GroupedRow({
  u,
  tagged,
  blockedReason,
  picks,
  onSelectMod,
  pendingRestart = false,
}: {
  u: ModUpdateCard;
  pendingRestart?: boolean;
  tagged: boolean;
  blockedReason?: string;
  picks: UpdatePicks;
  onSelectMod: (id: string) => void;
}) {
  const [open, setOpen] = useState(() => openedInPreview(u.modId));
  const id = useId();
  return (
    <li className={open ? 'ud-row ud-row-open' : 'ud-row'}>
      <div className="ud-line">
        {blockedReason ? <span className="md-cb-wrap" aria-hidden="true" /> : <UpdateTick u={u} picks={picks} />}
        <button type="button" className="ud-toggle" aria-expanded={open} aria-controls={id} onClick={() => setOpen((v) => !v)}>
          <ModIcon mod={{ id: u.modId, displayName: u.displayName, modrinthIconUrl: u.modrinthIconUrl }} size={24} />
          <span className="ud-name">
            {u.displayName}
            {blockedReason ? <span className="ud-blocked-why" style={{ display: 'block', fontWeight: 400 }}>{blockedReason}</span> : null}
          </span>
          <UpdateVersions u={u} />
          <span className="ud-tag">
            {pendingRestart ? <Tag tone="needs">Pending restart</Tag> : null}
            {blockedReason ? <Tag tone="serious">Can't update yet</Tag> : tagged ? <VerdictTag u={u} /> : null}
          </span>
          <span className="ud-caret" aria-hidden="true" />
        </button>
      </div>
      <div id={id} className="ud-body" hidden={!open}>
        {open ? <UpdateOpenRow u={u} onSelectMod={onSelectMod} /> : null}
      </div>
    </li>
  );
}

function CoUpdateGroupRow({
  entry,
  picks,
  onSelectMod,
  restartJars,
  restartModIds,
}: {
  restartJars: readonly string[];
  restartModIds?: ReadonlySet<string>;
  entry: Extract<UpdateDisplayEntry, { kind: 'group' }>;
  picks: UpdatePicks;
  onSelectMod: (id: string) => void;
}) {
  const [open, setOpen] = useState(() => entry.members.some((m) => openedInPreview(m.modId)));
  const id = useId();
  const checked = entry.members.every((m) => picks.isTicked(m));
  const canTick = entry.members.every((m) => picks.canTick(m));
  const leadMember = entry.members[0];
  const anyPending = entry.members.some((m) => isPendingUpdate(m, restartJars, restartModIds));

  return (
    <li className={open ? 'ud-row ud-row-open' : 'ud-row'}>
      <div className="ud-line">
        <label className="md-cb-wrap" onClick={(e) => e.stopPropagation()}>
          <input
            type="checkbox"
            checked={checked}
            disabled={!canTick}
            aria-label={`Include ${entry.title}`}
            onChange={() => picks.toggleGroup(entry.members)}
          />
        </label>
        <button type="button" className="ud-toggle" aria-expanded={open} aria-controls={id} onClick={() => setOpen((v) => !v)}>
          {leadMember ? (
            <ModIcon mod={{ id: leadMember.modId, displayName: leadMember.displayName, modrinthIconUrl: leadMember.modrinthIconUrl }} size={24} />
          ) : (
            <span />
          )}
          <span className="ud-name">{entry.title}</span>
          <span className="ud-ver">{`${entry.members.length} mods`}</span>
          <span className="ud-tag">
            {anyPending ? <Tag tone="needs">Pending restart</Tag> : null}
            <Tag tone="needs">Update together</Tag>
          </span>
          <span className="ud-caret" aria-hidden="true" />
        </button>
      </div>
      <div id={id} className="ud-body" hidden={!open}>
        {open ? (
          <div>
            <ul className="ud-group-members">
              {entry.members.map((m) => {
                const why = entry.whyByModId.get(m.modId.toLowerCase());
                return (
                  <li key={m.modId} className="ud-group-member">
                    <div>
                      <button type="button" className="ud-group-member-link" onClick={() => onSelectMod(m.modId)}>
                        {m.displayName}
                      </button>
                      {isPendingUpdate(m, restartJars, restartModIds) ? <Tag tone="needs">Pending restart</Tag> : null}
                      {why && why !== 'You selected this update.' ? (
                        <p className="ud-blocked-why">{why}</p>
                      ) : null}
                    </div>
                    <UpdateVersions u={m} />
                  </li>
                );
              })}
            </ul>
            {leadMember ? <UpdateOpenRow u={leadMember} onSelectMod={onSelectMod} /> : null}
          </div>
        ) : null}
      </div>
    </li>
  );
}

/** The update list: grouped sections with counts, combining co-updating groups into single rows. */
export function UpdatesGroupedList({ updates, updatePlan, picks, onSelectMod, restartJars = [], restartModIds }: UpdatesListProps) {
  return (
    <div className="ud-groups">
      {buildGroupedUpdateDisplay(updates, updatePlan).map((g) => (
        <section key={g.id} className="ud-group" aria-labelledby={`ud-g-${g.id}`}>
          <h3 className="ud-group-head" id={`ud-g-${g.id}`}>
            <span className={`ud-dot ud-dot-${g.id}`} aria-hidden="true" />
            {g.title}
            <span className="ud-group-count">{g.count}</span>
          </h3>
          <ul className="ud-list">
            {g.entries.map((entry) =>
              entry.kind === 'group' ? (
                <CoUpdateGroupRow key={entry.id} entry={entry} picks={picks} onSelectMod={onSelectMod} restartJars={restartJars} restartModIds={restartModIds} />
              ) : (
                <GroupedRow
                  key={entry.id}
                  u={entry.card}
                  tagged={g.id !== 'safe'}
                  blockedReason={entry.blockedReason}
                  pendingRestart={isPendingUpdate(entry.card, restartJars, restartModIds)}
                  picks={picks}
                  onSelectMod={onSelectMod}
                />
              ),
            )}
          </ul>
        </section>
      ))}
    </div>
  );
}
