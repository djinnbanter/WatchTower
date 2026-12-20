import type { ButtonHTMLAttributes } from 'react';

type Props = Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'aria-pressed'> & {
  selected: boolean;
  /** `filter` is the DeskMods chip. `choice` is the DeskAccount accent chip. */
  variant?: 'filter' | 'choice';
};

export function Chip({ selected, variant = 'filter', className, type = 'button', ...rest }: Props) {
  const cls = ['k-chip', variant === 'choice' ? 'k-chip-choice' : '', className].filter(Boolean).join(' ');
  return <button type={type} aria-pressed={selected} className={cls} {...rest} />;
}
