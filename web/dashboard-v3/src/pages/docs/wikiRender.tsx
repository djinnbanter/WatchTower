import { createElement, type MouseEvent, type ReactNode } from 'react';
import type { Block, Inline } from './wikiView';

/** What the page lets a rendered guide do: open another guide, or jump to a heading on this one. */
export type WikiActions = {
  hrefFor: (slug: string, anchor: string | null) => string;
  openGuide: (slug: string, anchor: string | null) => void;
  jumpTo: (anchor: string) => void;
};

function plainClick(e: MouseEvent): boolean {
  return e.button === 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey;
}

function InlineRun({ run, actions }: { run: Inline[]; actions: WikiActions }) {
  return (
    <>
      {run.map((n, i) => {
        switch (n.t) {
          case 'text':
            return n.text;
          case 'code':
            return (
              <code key={i} className="dc-code-inline">
                {n.text}
              </code>
            );
          case 'strong':
            return <strong key={i}>{n.text}</strong>;
          case 'em':
            return <em key={i}>{n.text}</em>;
          case 'wiki':
            return (
              <a
                key={i}
                className="dc-link"
                href={actions.hrefFor(n.slug, n.anchor)}
                onClick={(e) => {
                  if (!plainClick(e)) return;
                  e.preventDefault();
                  actions.openGuide(n.slug, n.anchor);
                }}
              >
                {n.label}
              </a>
            );
          case 'link':
            if (n.href.startsWith('#')) {
              return (
                <a
                  key={i}
                  className="dc-link"
                  href={n.href}
                  onClick={(e) => {
                    if (!plainClick(e)) return;
                    e.preventDefault();
                    actions.jumpTo(n.href.slice(1));
                  }}
                >
                  {n.label}
                </a>
              );
            }
            return (
              <a
                key={i}
                className="dc-link"
                href={n.href}
                target={n.external ? '_blank' : undefined}
                rel={n.external ? 'noopener noreferrer' : undefined}
              >
                {n.label}
              </a>
            );
        }
      })}
    </>
  );
}

/**
 * Draws parsed markdown. The page title already shows the guide's own H1, so that heading is skipped here and
 * every other heading sits one level lower to keep the page outline in order.
 */
export function WikiBlocks({ blocks, actions }: { blocks: Block[]; actions: WikiActions }): ReactNode {
  const run = (inline: Inline[]) => <InlineRun run={inline} actions={actions} />;
  let skippedTitle = false;
  return blocks.map((b, i) => {
    switch (b.t) {
      case 'heading': {
        if (b.level === 1 && !skippedTitle) {
          skippedTitle = true;
          return null;
        }
        const level = Math.min(6, Math.max(3, b.level + 1));
        return createElement(`h${level}`, { key: i, id: b.id, className: `dc-h dc-h${level}` }, run(b.inline));
      }
      case 'para':
        return (
          <p key={i} className="dc-p">
            {run(b.inline)}
          </p>
        );
      case 'hr':
        return <hr key={i} className="dc-hr" />;
      case 'quote':
        return (
          <blockquote key={i} className="dc-callout">
            {run(b.inline)}
          </blockquote>
        );
      case 'code':
        return (
          <pre key={i} className="dc-pre" tabIndex={0}>
            <code>{b.text}</code>
          </pre>
        );
      case 'ul':
        return (
          <ul key={i} className="dc-ul">
            {b.items.map((it, j) => (
              <li key={j}>{run(it)}</li>
            ))}
          </ul>
        );
      case 'ol':
        return (
          <ol key={i} className="dc-ol">
            {b.items.map((it, j) => (
              <li key={j}>{run(it)}</li>
            ))}
          </ol>
        );
      case 'checklist':
        return (
          <ul key={i} className="dc-checks">
            {b.items.map((it, j) => (
              <li key={j} data-done={it.done}>
                <span className="dc-box" aria-hidden="true">
                  {it.done ? '✓' : ''}
                </span>
                <span className="sr-only">{it.done ? 'Done: ' : 'To do: '}</span>
                <span>{run(it.inline)}</span>
              </li>
            ))}
          </ul>
        );
      case 'table':
        return (
          <div key={i} className="dc-table-wrap" tabIndex={0}>
            <table className="dc-table">
              <thead>
                <tr>
                  {b.head.map((c, j) => (
                    <th key={j} scope="col">
                      {run(c)}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {b.rows.map((row, r) => (
                  <tr key={r}>
                    {row.map((c, j) => (
                      <td key={j}>{run(c)}</td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        );
    }
  });
}
