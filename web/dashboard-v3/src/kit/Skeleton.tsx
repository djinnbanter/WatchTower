import type { ReactNode } from 'react';
import {
  ERROR_COPY,
  INSIGHTS_TAB_WIDTHS,
  LIST_ROWS,
  LIVE_TAB_WIDTHS,
  SKELETON_SHAPE,
  TRIAGE_BLOCKS,
  type SkeletonShape,
  type StatePage,
} from './pageState';

export type SkeletonRow = { w: string; h: number; gap?: number };

/** DeskLoading plate body: 70%, 90% and 55% lines, then a 170 by 46 block. */
export const PLATE_ROWS: SkeletonRow[] = [
  { w: '70%', h: 34 },
  { w: '90%', h: 14 },
  { w: '55%', h: 14 },
  { w: '170px', h: 46, gap: 14 },
];

type Props = {
  rows?: SkeletonRow[];
  /** The board's own plate padding, 32px 32px 26px. Leave off inside a panel that already pads. */
  plate?: boolean;
};

export function Skeleton({ rows = PLATE_ROWS, plate = false }: Props) {
  return (
    <div className={`k-sk-wrap${plate ? ' k-sk-plate' : ''}`} aria-hidden="true">
      {rows.map((r, i) => (
        <span key={i} className="k-sk" style={{ width: r.w, height: r.h, marginTop: r.gap }} />
      ))}
    </div>
  );
}

const sk = (w: string | number, h: number, fixed = false) => (
  <span className={`k-sk${fixed ? ' k-skp-fix' : ''}`} style={{ width: w, height: h }} />
);

function SkRows({ widths, height, count }: { widths: readonly number[]; height: number; count?: number }) {
  const list = count ? widths.slice(0, count) : widths;
  return (
    <>
      {list.map((w, i) => (
        <div key={i} className="k-skp-row" style={{ minHeight: height }}>
          {sk(64, 22, true)}
          <span className="k-skp-main">
            {sk(`${w}%`, 13)}
            {sk('30%', 10)}
          </span>
          {sk(48, 12, true)}
        </div>
      ))}
    </>
  );
}

function SkHead({ children }: { children?: ReactNode }) {
  return <div className="k-panel-head">{children ?? null}</div>;
}

function SkTabs({ widths }: { widths: readonly number[] }) {
  return (
    <div className="k-skp-tabs">
      {widths.map((w, i) => (
        <span key={i}>{sk(w, 22)}</span>
      ))}
    </div>
  );
}

function SkBody({ shape }: { shape: SkeletonShape }) {
  switch (shape) {
    case 'overview':
      return (
        <>
          <section className="k-panel">
            <SkHead>
              <h3 className="k-panel-title">Right now</h3>
            </SkHead>
            <Skeleton plate />
            <div className="k-skp-vitals">
              {[0, 1, 2, 3].map((i) => (
                <div key={i} className="k-skp-vital">
                  {sk('50%', 12)}
                  {sk('60%', 28)}
                  {sk('40%', 11)}
                </div>
              ))}
            </div>
          </section>
          <div>
            <h2 className="t-section k-skp-h2">Needs you</h2>
            <div className="k-panel">
              <SkRows widths={TRIAGE_BLOCKS[0]!.widths} height={TRIAGE_BLOCKS[0]!.height} />
            </div>
          </div>
        </>
      );
    case 'live':
      return (
        <>
          <SkTabs widths={LIVE_TAB_WIDTHS} />
          <div className="k-skp-pills">
            {[0, 1, 2].map((i) => (
              <span key={i}>{sk(120, 34)}</span>
            ))}
          </div>
          <div className="k-skp-grid k-skp-grid2">
            {[0, 1, 2, 3].map((i) => (
              <div key={i} className="k-skp-card">
                {sk('40%', 12)}
                {sk('100%', 140)}
              </div>
            ))}
          </div>
        </>
      );
    case 'insights':
      return (
        <>
          <SkTabs widths={INSIGHTS_TAB_WIDTHS} />
          <div className="k-skp-grid k-skp-grid4">
            {[0, 1, 2, 3].map((i) => (
              <div key={i} className="k-skp-card">
                {sk('55%', 12)}
                {sk('45%', 28)}
              </div>
            ))}
          </div>
          <section className="k-panel">
            <SkHead>
              <h3 className="k-panel-title">This week</h3>
            </SkHead>
            <div className="k-skp-chart">{sk('100%', 220)}</div>
          </section>
        </>
      );
    case 'triage':
      return (
        <>
          {TRIAGE_BLOCKS.map((b) => (
            <div key={b.title}>
              <h2 className="t-section k-skp-h2">{b.title}</h2>
              <div className="k-panel">
                <SkRows widths={b.widths} height={b.height} />
              </div>
            </div>
          ))}
        </>
      );
    case 'list':
      return (
        <>
          <div className="k-skp-toolbar">
            {sk(320, 46)}
            {sk(110, 46)}
            {sk(110, 46)}
          </div>
          <div className="k-panel">
            <SkRows widths={LIST_ROWS.widths} height={LIST_ROWS.height} />
          </div>
        </>
      );
    case 'panels':
      return (
        <>
          <div className="k-skp-grid k-skp-grid2">
            {[
              [80, 60],
              [70, 50],
            ].map(([a, c], i) => (
              <section key={i} className="k-panel">
                <SkHead>{sk(120, 14)}</SkHead>
                <div className="k-skp-pbody">
                  {sk(`${a}%`, 16)}
                  {sk('100%', 13)}
                  {sk(`${c}%`, 13)}
                </div>
              </section>
            ))}
          </div>
          <section className="k-panel">
            <SkHead>{sk(120, 14)}</SkHead>
            <SkRows widths={LIST_ROWS.widths} height={LIST_ROWS.height} count={4} />
          </section>
        </>
      );
  }
}

/** DeskLoading: the page title is already on screen, this fills the rest with the shape of what is coming. */
export function PageSkeleton({ page, what }: { page: StatePage; what?: string }) {
  const shape = SKELETON_SHAPE[page];
  return (
    <>
      <p role="status" className="sr-only">
        Loading {what ?? ERROR_COPY[page].what}
      </p>
      <div className="k-skp" aria-hidden="true">
        <SkBody shape={shape} />
      </div>
    </>
  );
}
