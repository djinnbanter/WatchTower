import type { ComponentProps } from 'react';
import { Panel } from '../../kit/Panel';
import { WELCOME } from './setupCopy';
import type { portWarning } from './setupView';
import HostRow from './HostRow';
import { Tick, Warn } from './SetupRail';

/** The port warning, shown on Welcome and again on Review (board: showPort). */
export function PortNote({ port, wikiHref }: { port: ReturnType<typeof portWarning>; wikiHref: string }) {
  if (!port.show) return null;
  return (
    <div role="note" className="su-warn">
      <Warn />
      <span>
        <b>{port.headline}</b> <span>{port.detail}</span>{' '}
        <a className="st-link" href={wikiHref} target="_blank" rel="noreferrer">
          {port.linkLabel}
        </a>
      </span>
    </div>
  );
}

/** Step 1: what was found on this server, the three promises and the owner-only note. */
export default function StepWelcome({ facts, port, wikiHref, host }: { facts: { k: string; v: string }[]; port: ReturnType<typeof portWarning>; wikiHref: string; host: ComponentProps<typeof HostRow> }) {
  return (
    <div className="su-stack su-enter">
      <PortNote port={port} wikiHref={wikiHref} />
      <Panel title={WELCOME.panel} level={2} flush>
        <dl className="su-facts">
          {facts.map((f) => (
            <div key={f.k}>
              <dt>{f.k}</dt>
              <dd>{f.v}</dd>
            </div>
          ))}
        </dl>
        <HostRow {...host} />
      </Panel>
      <ul className="su-promises">
        {WELCOME.promises.map((p) => (
          <li key={p.t}>
            <Tick size={20} sw={2.2} />
            <span>
              <b>{p.t}</b> <span>{p.d}</span>
            </span>
          </li>
        ))}
      </ul>
      <p className="st-note">{WELCOME.note}</p>
    </div>
  );
}
