import { useId, useMemo, useState } from 'react';
import { Chip } from '../../kit/Chip';
import { Toggle } from '../../kit/Toggle';
import {
  buildSections,
  notDefaultPaths,
  controlFor,
  defaultValue,
  differsFromDefault,
  filterSections,
  rangeError,
  readableName,
  selectOptions,
} from './configForm';
import { numberFromText, numberTextValid, type TomlFormField } from './tomlForm';
import './mods-config-form.css';

export type ConfigFormProps = {
  fields: TomlFormField[];
  initialFields: TomlFormField[];
  arrayDrafts: Record<string, string>;
  arrayErrors: Record<string, string>;
  onSet: (path: string, value: unknown, raw?: string) => void;
  onArray: (leaf: TomlFormField, text: string) => void;
  onReset: (leaf: TomlFormField) => void;
};

const LONG_NOTE = 150;

function Note({ id, text }: { id: string; text: string }) {
  const [open, setOpen] = useState(false);
  const long = text.length > LONG_NOTE || text.split('\n').length > 2;
  return (
    <div className="cf-note-wrap">
      <p id={id} className={`cf-note${long && !open ? ' cf-note-clamp' : ''}`}>
        {text}
      </p>
      {long ? (
        <button type="button" className="cf-more" aria-expanded={open} aria-controls={id} onClick={() => setOpen(!open)}>
          {open ? 'Show less' : 'Show more'}
        </button>
      ) : null}
    </div>
  );
}

function Row({
  leaf,
  props,
}: {
  leaf: TomlFormField;
  props: ConfigFormProps;
}) {
  const { onSet, onArray, onReset, arrayDrafts, arrayErrors } = props;
  const uid = useId();
  const inputId = `${uid}-in`;
  const noteId = `${uid}-note`;
  const errId = `${uid}-err`;
  const name = readableName(leaf.key);
  const control = controlFor(leaf);
  const isNum = leaf.kind === 'integer' || leaf.kind === 'number';
  const text = leaf.raw ?? String(leaf.value ?? '');
  const numBad = isNum && leaf.raw !== undefined && !numberTextValid(leaf.kind, leaf.raw);
  const outOfRange = isNum && !numBad ? rangeError(leaf, text) : null;
  const arrErr = arrayErrors[leaf.path];
  const err = numBad
    ? leaf.kind === 'integer'
      ? 'Enter a whole number.'
      : 'Enter a valid number.'
    : (outOfRange ?? arrErr ?? null);
  const describedBy = [leaf.comment ? noteId : '', err ? errId : ''].filter(Boolean).join(' ') || undefined;
  const dv = differsFromDefault(leaf) ? defaultValue(leaf) : null;

  let ctl;
  if (control === 'toggle') {
    ctl = (
      <Toggle id={inputId} checked={leaf.value === true} onChange={(next) => onSet(leaf.path, next)}>
        {leaf.value === true ? 'On' : 'Off'}
      </Toggle>
    );
  } else if (control === 'select') {
    const options = selectOptions(leaf);
    const current = String(leaf.value ?? '');
    const choices = options.includes(current) ? options : [current, ...options];
    ctl = (
      <select
        id={inputId}
        className="md-select cf-select"
        value={current}
        aria-describedby={describedBy}
        onChange={(e) => {
          const v = e.target.value;
          if (isNum) onSet(leaf.path, numberFromText(leaf.kind, v), v);
          else onSet(leaf.path, v);
        }}
      >
        {choices.map((o) => (
          <option key={o} value={o}>
            {o}
          </option>
        ))}
      </select>
    );
  } else if (control === 'number') {
    ctl = (
      <input
        id={inputId}
        type="text"
        inputMode="decimal"
        className="md-input cf-input cf-input-num"
        value={text}
        aria-invalid={Boolean(numBad || outOfRange)}
        aria-describedby={describedBy}
        onChange={(e) => {
          const t = e.target.value;
          const next = numberTextValid(leaf.kind, t) ? numberFromText(leaf.kind, t) : leaf.value;
          onSet(leaf.path, next, t);
        }}
      />
    );
  } else if (control === 'list') {
    ctl = (
      <input
        id={inputId}
        type="text"
        className="md-input cf-input cf-input-wide"
        value={arrayDrafts[leaf.path] ?? JSON.stringify(leaf.value ?? [])}
        aria-invalid={Boolean(arrErr)}
        aria-describedby={describedBy}
        onChange={(e) => onArray(leaf, e.target.value)}
      />
    );
  } else {
    ctl = (
      <input
        id={inputId}
        type="text"
        className="md-input cf-input cf-input-wide"
        value={String(leaf.value ?? '')}
        aria-describedby={describedBy}
        onChange={(e) => onSet(leaf.path, e.target.value)}
      />
    );
  }

  return (
    <li className="cf-row">
      <div className="cf-meta">
        <label htmlFor={inputId} className="cf-name">
          {name}
        </label>
        <span className="cf-key">{leaf.key}</span>
        {leaf.comment ? <Note id={noteId} text={leaf.comment} /> : null}
        {leaf.range ? <span className="cf-range">Range: {leaf.range.text}</span> : null}
      </div>
      <div className="cf-ctl">
        {ctl}
        {err ? (
          <span id={errId} className="md-field-err" role="alert">
            {err}
          </span>
        ) : null}
        {dv ? (
          <button
            type="button"
            className="cf-default"
            aria-label={`Reset ${name} to its default, ${leaf.default}`}
            onClick={() => onReset(leaf)}
          >
            Default: {leaf.default} · Reset
          </button>
        ) : null}
      </div>
    </li>
  );
}

export function ConfigSections(props: ConfigFormProps) {
  const { fields } = props;
  const [query, setQuery] = useState('');
  const [notDefaultOnly, setNotDefaultOnly] = useState(false);
  const cards = useMemo(() => buildSections(fields), [fields]);
  const notDefault = useMemo(() => notDefaultPaths(fields), [fields]);
  const total = cards.reduce((n, c) => n + c.rows.length, 0);
  const shown = useMemo(() => filterSections(cards, { query, notDefaultOnly, notDefault }), [cards, query, notDefaultOnly, notDefault]);
  const shownCount = shown.reduce((n, c) => n + c.rows.length, 0);
  const filtering = query.trim() !== '' || notDefaultOnly;

  return (
    <div className="cf-form">
      <div className="cf-toolbar">
        <input
          type="search"
          className="md-input cf-search"
          aria-label="Search settings"
          placeholder="Search settings"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
        <Chip selected={notDefaultOnly} onClick={() => setNotDefaultOnly(!notDefaultOnly)}>
          Not default ({notDefault.size})
        </Chip>
        <span className="cf-count md-muted" role="status" aria-live="polite">
          {filtering ? `${shownCount} of ${total} settings` : `${total} settings`}
        </span>
      </div>
      {shown.length === 0 ? (
        <p className="cf-empty md-muted">
          {notDefaultOnly && !query.trim() ? 'Every setting is at its default.' : 'No setting matches that search.'}
        </p>
      ) : (
        shown.map((card) => (
          <section key={card.path || '_general'} className="cf-card" aria-label={card.title}>
            <header className="cf-card-head">
              <h4 className="cf-card-title">{card.title}</h4>
              {card.path ? <span className="cf-key">[{card.path}]</span> : null}
              {card.comment ? <p className="cf-card-note">{card.comment}</p> : null}
            </header>
            <ul className="cf-rows">
              {card.rows.map((leaf) => (
                <Row key={leaf.path} leaf={leaf} props={props} />
              ))}
            </ul>
          </section>
        ))
      )}
    </div>
  );
}
