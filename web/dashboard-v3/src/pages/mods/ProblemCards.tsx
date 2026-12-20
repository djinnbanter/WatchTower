import { useState } from 'react';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { Tag, type Tone } from '../../kit/Tag';
import { safeExternalUrl } from './ModsListPanels';
import { ProblemByMod } from './ProblemByMod';
import { splitStepIds } from './problemDetail';
import type { ProblemCard, ProblemRow } from './problemsView';
import type { ModCapabilities } from './view';
import type { ExplainerDataFile } from '../../features/modExplainer';
import './mods-problems.css';

const VERDICT_TONE: Record<ProblemCard['verdict'], Tone> = {
  fix_this: 'serious',
  tell_author: 'needs',
  nothing_to_do: 'neutral',
};

/** Groups shown before "and N more". */
export const GROUP_LIMIT = 6;

/** Ids shown under Technical details before "and N more". */
export const ID_LIMIT = 20;

export function countText(card: Pick<ProblemCard, 'lines'>): string {
  if (card.lines <= 0) return '';
  return card.lines === 1 ? '1 line in the log' : `${card.lines.toLocaleString('en-US')} lines in the log`;
}

const FILE_KIND_LABEL: Record<string, string> = {
  loot_table: 'Loot table',
  loot: 'Loot table',
  recipe: 'Recipe',
  advancement: 'Advancement',
  tag: 'Tag',
  file: 'File',
};

export function fileKindLabel(kind: string): string {
  return FILE_KIND_LABEL[kind] ?? (kind.replace(/_/g, ' ').replace(/^./, (c) => c.toUpperCase()) || 'File');
}

export function fileDetail(df: ExplainerDataFile): string {
  const parts: string[] = [];
  if (df.missing) {
    const what = df.missingKind ? df.missingKind.replace(/_/g, ' ') : 'item';
    parts.push(`Wants ${what} ${df.missing}${df.missingMod ? ' (that mod is not installed)' : ''}`);
  } else if (df.missingMod) {
    parts.push('Names a mod that is not installed');
  }
  if (df.part) parts.push(df.part);
  if (df.day) parts.push(df.day);
  return parts.join(', ') || 'No detail';
}

type CardProps = {
  card: ProblemCard;
  caps: ModCapabilities;
  ackBusy: boolean;
  ackError?: string;
  onSelectMod: (modId: string) => void;
  onAckIssue: (issueKey: string, reviewed: boolean) => void;
};

function Groups({ card }: { card: ProblemCard }) {
  if (card.groups.length === 0) return null;
  const shown = card.groups.slice(0, GROUP_LIMIT);
  const rest = card.groups.slice(GROUP_LIMIT);
  const restLines = rest.reduce((n, g) => n + g.count, 0);
  return (
    <ul className="mp-groups" aria-label="Mods this is about">
      {shown.map((g) => (
        <li key={g.namespace || g.name}>
          <span className="mp-group-name">{g.name}</span>
          {g.count > 0 ? <span className="mp-group-count">{g.count}</span> : null}
        </li>
      ))}
      {rest.length > 0 ? (
        <li>
          <span className="mp-group-name">and {rest.length} more</span>
          {restLines > 0 ? <span className="mp-group-count">{restLines}</span> : null}
        </li>
      ) : null}
    </ul>
  );
}

function TechnicalDetails({ card, showFiles = true }: { card: ProblemCard; showFiles?: boolean }) {
  const sampled = card.dataFiles.length;
  const hasAny =
    card.dataFiles.length > 0 || card.sampleLines.length > 0 || card.topRecipes.length > 0 || card.modId;
  if (!hasAny) return null;
  return (
    <Disclosure summary="Technical details">
      <div className="mp-tech">
        <p className="md-muted-note">
          Mod id <span className="md-mono">{card.modId}</span>
        </p>
        {showFiles && card.files > 0 ? (
          <p className="md-muted-note">
            {card.files.toLocaleString('en-US')} data {card.files === 1 ? 'file' : 'files'} named
            {card.files > sampled && sampled > 0 ? `, the first ${sampled} are listed` : ''}.
          </p>
        ) : null}
        {showFiles && card.dataFiles.length > 0 ? (
          <ul className="mp-ids" aria-label="Files and ids">
            {card.dataFiles.slice(0, ID_LIMIT).map((df, idx) => (
              <li key={`${df.file}-${idx}`}>
                <span className="md-mono">{df.file}</span>
                <span className="md-muted-note">
                  {fileKindLabel(df.kind)}. {fileDetail(df)}
                </span>
              </li>
            ))}
            {Math.max(card.files, card.dataFiles.length) > ID_LIMIT ? (
              <li className="md-muted-note">and {(Math.max(card.files, card.dataFiles.length) - ID_LIMIT).toLocaleString('en-US')} more</li>
            ) : null}
          </ul>
        ) : null}
        {card.topRecipes.length > 0 ? (
          <div>
            <p className="md-muted-note">Recipes it affects</p>
            <ul className="md-prob-steps">
              {card.topRecipes.map((r) => (
                <li key={r} className="md-mono">
                  {r}
                </li>
              ))}
            </ul>
          </div>
        ) : null}
        {card.sampleLines.length > 0 ? (
          <div>
            <p className="md-muted-note">Lines from the log</p>
            <pre className="md-log-pre">{card.sampleLines.join('\n')}</pre>
          </div>
        ) : null}
      </div>
    </Disclosure>
  );
}

export function ProblemCardView({ card, caps, ackBusy, ackError, onSelectMod, onAckIssue }: CardProps) {
  const docHref = safeExternalUrl(card.docUrl);
  const count = countText(card);
  const canOpen = card.modId && card.modId !== '__pack';
  return (
    <li className="mp-card">
      <div className="mp-card-head">
        <Tag tone={VERDICT_TONE[card.verdict]}>{card.verdictLabel}</Tag>
        {canOpen ? (
          <button type="button" className="md-mod-link mp-card-name" onClick={() => onSelectMod(card.modId)}>
            {card.displayName}
          </button>
        ) : (
          <span className="mp-card-name">{card.displayName}</span>
        )}
        {count ? <span className="mp-card-count">{count}</span> : null}
      </div>

      {card.reason ? <p className="mp-reason">{card.reason}</p> : null}

      {card.reasons.length > 1 ? (
        <ul className="mp-also">
          {card.reasons.slice(1).map((r) => (
            <li key={r.kind || r.sentence}>{r.sentence}</li>
          ))}
        </ul>
      ) : null}

      <Groups card={card} />

      {card.notes.length > 0 ? (
        <ul className="mp-notes">
          {card.notes.map((n) => (
            <li key={n.id}>
              <span className="mp-note-label">{n.label}</span>
              <span className="mp-note-title">{n.title}</span>
              {n.detail && n.detail !== n.title ? <span className="mp-note-detail">{n.detail}</span> : null}
              {n.fixSteps.length > 0 ? (
                <ol className="md-prob-steps">
                  {n.fixSteps.map((s, i) => (
                    <li key={`${n.id}-${i}`}>{s}</li>
                  ))}
                </ol>
              ) : null}
              {n.hints.length > 0 ? <span className="md-muted-note">{n.hints.join(' ')}</span> : null}
            </li>
          ))}
        </ul>
      ) : null}

      {card.fixSteps.length > 0 ? (
        <ol className="md-prob-steps">
          {card.fixSteps.map((s, i) => (
            <li key={`${card.modId}-fix-${i}`}>{s}</li>
          ))}
        </ol>
      ) : null}

      <TechnicalDetails card={card} />

      {card.issueKey || docHref ? (
        <div className="mp-card-actions">
          {card.issueKey ? (
            <Button
              kind="ghost"
              small
              disabled={!caps.canWrite || ackBusy}
              aria-busy={ackBusy || undefined}
              title={!caps.canWrite ? caps.writeBlockedTitle : undefined}
              onClick={() => onAckIssue(card.issueKey, !card.reviewed)}
            >
              {ackBusy ? 'Saving' : card.reviewed ? 'Show again' : 'Mark as seen'}
            </Button>
          ) : null}
          {docHref ? (
            <a href={docHref} target="_blank" rel="noopener noreferrer" className="md-ext-link">
              Read more
            </a>
          ) : null}
        </div>
      ) : null}
      {ackError ? (
        <p className="md-inline-error" role="alert">
          {ackError}
        </p>
      ) : null}
    </li>
  );
}

export type ProblemCardListProps = Omit<CardProps, 'card' | 'ackBusy' | 'ackError'> & {
  cards: ProblemCard[];
  ackBusyKey: string | null;
  ackError: { key: string; message: string } | null;
};

export function ProblemCardList({ cards, ackBusyKey, ackError, ...rest }: ProblemCardListProps) {
  return (
    <ul className="mp-list">
      {cards.map((card) => (
        <ProblemCardView
          key={card.modId}
          card={card}
          ackBusy={Boolean(card.issueKey) && ackBusyKey === card.issueKey}
          ackError={card.issueKey && ackError?.key === card.issueKey ? ackError.message : undefined}
          {...rest}
        />
      ))}
    </ul>
  );
}

type RowProps = Omit<CardProps, 'card' | 'ackBusy' | 'ackError'> & {
  row: ProblemRow;
  open: boolean;
  onToggle: () => void;
  ackBusyKey: string | null;
  ackError: { key: string; message: string } | null;
};

/** One mod as one line. Opening it shows the reason, the mods it names, its own steps and the details. */
export function ProblemRowView({ row, open, onToggle, caps, ackBusyKey, ackError, onSelectMod, onAckIssue }: RowProps) {
  const card = row.detail;
  const docHref = safeExternalUrl(card.docUrl);
  const count = countText(card);
  const canOpen = card.modId && card.modId !== '__pack';
  const ackBusy = Boolean(card.issueKey) && ackBusyKey === card.issueKey;
  const err = card.issueKey && ackError?.key === card.issueKey ? ackError.message : undefined;
  const bodyId = `mp-row-${card.modId}`;
  return (
    <li className="mp-row" data-open={open || undefined}>
      <button type="button" className="mp-row-head" aria-expanded={open} aria-controls={bodyId} onClick={onToggle}>
        <Tag tone={VERDICT_TONE[card.verdict]}>{row.verdictLabel}</Tag>
        <span className="mp-row-name">{row.modName}</span>
        <span className="mp-row-lines">{count}</span>
        <span className="mp-row-reason">{row.shortReason}</span>
        <span className="mp-row-chev" aria-hidden="true" />
      </button>
      {open ? (
        <div className="mp-row-body" id={bodyId}>
          <ProblemByMod
            card={card}
            tech={<TechnicalDetails card={card} showFiles={false} />}
            canReadLines={caps.canWrite}
          />
          <div className="mp-card-actions">
            {canOpen ? (
              <Button kind="ghost" small onClick={() => onSelectMod(card.modId)}>
                Open mod
              </Button>
            ) : null}
            {card.issueKey ? (
              <Button
                kind="ghost"
                small
                disabled={!caps.canWrite || ackBusy}
                aria-busy={ackBusy || undefined}
                title={!caps.canWrite ? caps.writeBlockedTitle : undefined}
                onClick={() => onAckIssue(card.issueKey, !card.reviewed)}
              >
                {ackBusy ? 'Saving' : card.reviewed ? 'Show again' : 'Mark as seen'}
              </Button>
            ) : null}
            {docHref ? (
              <a href={docHref} target="_blank" rel="noopener noreferrer" className="md-ext-link">
                Read more
              </a>
            ) : null}
          </div>
          {err ? (
            <p className="md-inline-error" role="alert">
              {err}
            </p>
          ) : null}
        </div>
      ) : null}
    </li>
  );
}

export type ProblemRowListProps = Omit<RowProps, 'row' | 'open' | 'onToggle'> & {
  rows: ProblemRow[];
  /** Steps every row shares, shown once above the rows. */
  sharedSteps?: string[];
};

/** Preview only: `?prob=<mod id>` opens that row on load, so a preview link can show an open row. */
function previewOpenProblem(ids: readonly string[]): string | null {
  if (typeof window === 'undefined' || !import.meta.env?.DEV) return null;
  const want = new URLSearchParams(window.location.search).get('prob');
  return want && ids.includes(want) ? want : null;
}

/** Rows of one group. Only one is open at a time. */
export function ProblemRowList({ rows, sharedSteps = [], ...rest }: ProblemRowListProps) {
  const [openId, setOpenId] = useState<string | null>(() => previewOpenProblem(rows.map((r) => r.modId)));
  return (
    <>
      {sharedSteps.length > 0 ? (
        <div className="mp-shared">
          <p className="mp-shared-title">Do this for every mod in this list</p>
          <ol className="md-prob-steps">
            {sharedSteps.map((st, i) => (
              <li key={i}>{splitStepIds(st).text}</li>
            ))}
          </ol>
        </div>
      ) : null}
      <ul className="mp-rows">
        {rows.map((row) => (
          <ProblemRowView
            key={row.modId}
            row={row}
            open={openId === row.modId}
            onToggle={() => setOpenId(openId === row.modId ? null : row.modId)}
            {...rest}
          />
        ))}
      </ul>
    </>
  );
}
