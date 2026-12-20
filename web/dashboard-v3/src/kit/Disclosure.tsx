import { useId, useState } from 'react';
import type { ReactNode } from 'react';

type Props = {
  summary: ReactNode;
  open?: boolean;
  onToggle?: (open: boolean) => void;
  children: ReactNode;
};

export function Disclosure({ summary, open, onToggle, children }: Props) {
  const [inner, setInner] = useState(false);
  const isOpen = open ?? inner;
  const id = useId();
  return (
    <div className="k-disc">
      <button
        type="button"
        className="k-disc-btn"
        aria-expanded={isOpen}
        aria-controls={id}
        onClick={() => {
          setInner(!isOpen);
          onToggle?.(!isOpen);
        }}
      >
        <span className="k-disc-mark" aria-hidden="true" />
        <span>{summary}</span>
      </button>
      <div id={id} className="k-disc-body" hidden={!isOpen}>{children}</div>
    </div>
  );
}
