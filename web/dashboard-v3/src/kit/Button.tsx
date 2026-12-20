import type { ButtonHTMLAttributes } from 'react';

export type ButtonKind = 'primary' | 'ghost' | 'danger';

type Props = ButtonHTMLAttributes<HTMLButtonElement> & {
  kind?: ButtonKind;
  small?: boolean;
};

export function Button({ kind = 'primary', small = false, className, type = 'button', ...rest }: Props) {
  const cls = ['k-btn', `k-btn-${kind}`, small ? 'k-btn-small' : '', className].filter(Boolean).join(' ');
  return <button type={type} className={cls} {...rest} />;
}
