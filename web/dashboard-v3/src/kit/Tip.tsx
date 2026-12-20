import { cloneElement, useEffect, useId, useRef, useState } from 'react';
import type { ReactElement } from 'react';

type Props = {
  /** The tip text. Keep it the same words a screen reader gets. */
  text: string;
  /** One element: the link or button the tip belongs to. */
  children: ReactElement<object>;
  /** Point the child at the tip with aria-describedby. Turn off when the child's aria-label already says the same. */
  describes?: boolean;
};

type Spot = { left: number; top: number };

/**
 * A small hover and focus tip that sits to the right of what it describes, so it
 * clears the collapsed menu. It never takes clicks. Escape hides it.
 */
export function Tip({ text, children, describes = true }: Props) {
  const id = useId();
  const wrap = useRef<HTMLSpanElement>(null);
  const [spot, setSpot] = useState<Spot | null>(null);

  function show() {
    const r = wrap.current?.getBoundingClientRect();
    if (r) setSpot({ left: r.right + 8, top: r.top + r.height / 2 });
  }
  const hide = () => setSpot(null);

  useEffect(() => {
    if (!spot) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setSpot(null);
    };
    window.addEventListener('keydown', onKey);
    window.addEventListener('scroll', hide, true);
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('scroll', hide, true);
    };
  }, [spot]);

  const child = describes ? cloneElement(children as ReactElement<{ 'aria-describedby'?: string }>, { 'aria-describedby': id }) : children;
  return (
    <span className="k-tip-wrap" ref={wrap} onMouseEnter={show} onMouseLeave={hide} onFocus={show} onBlur={hide}>
      {child}
      <span
        id={id}
        role="tooltip"
        className="k-tip"
        data-open={spot ? 'true' : 'false'}
        style={spot ? { left: spot.left, top: spot.top } : undefined}
      >
        {text}
      </span>
    </span>
  );
}
