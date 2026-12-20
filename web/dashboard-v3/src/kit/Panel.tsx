import { useId } from 'react';
import type { ReactNode } from 'react';

type Props = {
  title?: ReactNode;
  note?: ReactNode;
  children: ReactNode;
  flush?: boolean;
  /** Heading level for the title, so it fits the page outline. */
  level?: 2 | 3 | 4;
};

export function Panel({ title, note, children, flush = false, level = 3 }: Props) {
  const titleId = useId();
  const Heading = `h${level}` as const;
  const hasHead = title !== undefined || note !== undefined;
  const bodyClass = flush ? 'k-panel-flush' : hasHead ? 'k-panel-body k-panel-body-headed' : 'k-panel-body';
  return (
    <section className="k-panel" aria-labelledby={title !== undefined ? titleId : undefined}>
      {hasHead && (
        <div className="k-panel-head">
          {title !== undefined && (
            <Heading id={titleId} className="k-panel-title">
              {title}
            </Heading>
          )}
          {note !== undefined && <span className="k-panel-note">{note}</span>}
        </div>
      )}
      <div className={bodyClass}>{children}</div>
    </section>
  );
}
