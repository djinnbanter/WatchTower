import type { ReactNode } from 'react';

type Props = {
  /** Id for the checkbox, so a label elsewhere can point at it. */
  id?: string;
  controls?: string;
  checked: boolean;
  onChange: (next: boolean) => void;
  children: ReactNode;
  disabled?: boolean;
};

export function Toggle({ id, checked, onChange, children, disabled, controls }: Props) {
  return (
    <label className="k-toggle">
      <input id={id} type="checkbox" aria-controls={controls} checked={checked} disabled={disabled} onChange={(e) => onChange(e.target.checked)} />
      <span>{children}</span>
    </label>
  );
}
