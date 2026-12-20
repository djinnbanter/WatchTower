import { useMemo, useState } from 'react';
import { aboutLines, parseModrinthText, type Block, type Span } from './modrinthText';

function SpanView({ span }: { span: Span }) {
  if (span.img) {
    const pic = <img className="md-mr-img" src={span.img} alt={span.text} loading="lazy" decoding="async" referrerPolicy="no-referrer" />;
    return span.href ? (
      <a href={span.href} target="_blank" rel="noopener noreferrer" className="md-mr-imglink">
        {pic}
        <span className="sr-only"> (opens in a new tab)</span>
      </a>
    ) : (
      pic
    );
  }
  let node: React.ReactNode = span.text;
  if (span.bold) node = <strong>{node}</strong>;
  if (span.italic) node = <em>{node}</em>;
  if (span.href) {
    node = (
      <a href={span.href} target="_blank" rel="noopener noreferrer" className="md-ext-link">
        {node}
        <span aria-hidden="true"> {'↗'}</span>
        <span className="sr-only"> (opens in a new tab)</span>
      </a>
    );
  }
  return <>{node}</>;
}

function Spans({ spans }: { spans: Span[] }) {
  return (
    <>
      {spans.map((s, i) => (
        <SpanView key={i} span={s} />
      ))}
    </>
  );
}

const CUT_NOTE = /^read the full page on modrinth/i;

function BlockView({ b }: { b: Block }) {
  switch (b.type) {
    case 'h':
      return (
        <h4 className="md-mr-head">
          <Spans spans={b.spans} />
        </h4>
      );
    case 'quote':
      return (
        <blockquote className="md-mr-quote">
          <Spans spans={b.spans} />
        </blockquote>
      );
    case 'hr':
      return <hr className="md-mr-hr" />;
    case 'code':
      return (
        <pre className="md-mr-code">
          <code>{b.code}</code>
        </pre>
      );
    case 'table':
      return (
        <div className="md-mr-table-wrap">
          <table className="md-mr-table">
            <thead>
              <tr>
                {(b.head ?? []).map((c, i) => (
                  <th key={i} scope="col">
                    <Spans spans={c} />
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {(b.rows ?? []).map((r, i) => (
                <tr key={i}>
                  {r.map((c, j) => (
                    <td key={j}>
                      <Spans spans={c} />
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      );
    default:
      return (
        <p className="md-mr-p">
          <Spans spans={b.spans} />
        </p>
      );
  }
}

type Props = {
  markdown: string;
  /** Show the whole text, no Read more button. */
  full?: boolean;
  /** Load pictures from the page. Pass true only while Modrinth lookup is on. */
  images?: boolean;
  /** The mod's Modrinth page. When given, a link to it ends the text. */
  modrinthUrl?: string;
};

/** Modrinth page text as plain React elements. Nothing is injected as HTML. */
export function ModrinthTextView({ markdown, full = false, images = false, modrinthUrl }: Props) {
  const [openState, setOpen] = useState(false);
  const open = full || openState;
  const link = modrinthUrl && /^https:\/\//i.test(modrinthUrl) ? modrinthUrl : undefined;
  const parsed = useMemo(() => parseModrinthText(markdown, { images }), [markdown, images]);
  let blocks = parsed;
  // The server ends a cut body with its own "Read the full page" line; the link below replaces it.
  const last = blocks[blocks.length - 1];
  if (link && last && last.type === 'p' && CUT_NOTE.test(last.spans.map((s) => s.text).join('').trim())) blocks = blocks.slice(0, -1);
  const { shown, hidden } = aboutLines(blocks, open);
  const out: React.ReactNode[] = [];
  let items: Block[] = [];
  const flush = (key: string) => {
    if (items.length === 0) return;
    out.push(
      <ul key={key} className="md-mr-list">
        {items.map((b, i) => (
          <li key={i} style={b.depth ? { marginLeft: `${b.depth * 20}px` } : undefined}>
            <Spans spans={b.spans} />
          </li>
        ))}
      </ul>,
    );
    items = [];
  };
  shown.forEach((b, i) => {
    if (b.type === 'li') {
      items.push(b);
      return;
    }
    flush(`ul-${i}`);
    out.push(<BlockView key={i} b={b} />);
  });
  flush('ul-end');
  const showEnd = full || hidden === 0;
  return (
    <div className="md-mr">
      {out}
      {!full && (hidden > 0 || open) ? (
        <button type="button" className="md-mr-more" aria-expanded={open} onClick={() => setOpen(!open)}>
          {open ? 'Show less' : 'Read more'}
        </button>
      ) : null}
      {link && (showEnd || open) ? (
        <a href={link} target="_blank" rel="noopener noreferrer" className="md-ext-link md-mr-full">
          Read the full page on Modrinth
          <span aria-hidden="true"> {'↗'}</span>
          <span className="sr-only"> (opens in a new tab)</span>
        </a>
      ) : null}
    </div>
  );
}
