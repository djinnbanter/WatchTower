import { Link } from 'wouter';
import type { AboutParts } from './types';
import './about.css';

/** Settings > About as three cards: WatchTower, This server, and the Rulebook across the full width. */
export default function AboutCards(p: AboutParts) {
  return (
    <div className="st-stack">
      <div className="ab-cards">
        <section className="st-panel ab-card" aria-labelledby="ab-wt">
          <div className="st-about-head">
            <h3 id="ab-wt">
              WatchTower <span className="ab-ver">{p.version}</span>
            </h3>
          </div>
          <p className="st-update">
            <span aria-live="polite">{p.checking ? 'Checking…' : p.updateLine}</span>
            {p.checkButton}
          </p>
          {p.setupAgain}
        </section>
        <section className="st-panel ab-card" aria-labelledby="ab-srv">
          <div className="st-about-head">
            <h3 id="ab-srv">This server</h3>
          </div>
          {p.bind.show ? (
            <p className="st-warn ab-bind" role="note">
              {p.bind.text}{' '}
              <Link href={p.bind.href} className="st-link">
                Read how to lock it down
              </Link>
            </p>
          ) : null}
          <dl className="ab-facts">
            {p.facts.map((f) => (
              <div key={f.k}>
                <dt>{f.k}</dt>
                <dd>{f.v}</dd>
              </div>
            ))}
          </dl>
        </section>
        <div className="ab-wide">{p.rulebook}</div>
      </div>
      {p.footer}
    </div>
  );
}
