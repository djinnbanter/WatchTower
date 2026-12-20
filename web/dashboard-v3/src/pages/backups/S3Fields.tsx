import type { S3Form } from './cloudForm';
import { S3 } from '../setup/setupCopy';

export type S3Classes = { grid: string; field: string; wide: string; opt: string };

type Props = {
  form: S3Form;
  onChange: (key: keyof S3Form, value: string) => void;
  cls: S3Classes;
  /** A key and secret are already saved: the two fields say so and may stay blank. */
  savedKeys?: boolean;
  disabled?: boolean;
  /** Keeps focus and the typed text while a save is running. */
  readOnly?: boolean;
};

/** The six S3-style fields, in the wizard's order. The wizard and Settings pass their own class names. */
export function S3Fields({ form, onChange, cls, savedKeys = false, disabled = false, readOnly = false }: Props) {
  const field = (k: keyof S3Form, label: string, o: { opt?: boolean; ph?: string; type?: string; wide?: boolean; saved?: boolean }) => (
    <label className={`${cls.field}${o.wide ? ` ${cls.wide}` : ''}`}>
      {label} {o.opt ? <span className={cls.opt}>{S3.optional}</span> : null}
      <input
        type={o.type ?? 'text'}
        autoComplete="off"
        spellCheck={false}
        placeholder={o.saved ? S3.savedKey : o.ph}
        value={form[k]}
        disabled={disabled}
        readOnly={readOnly}
        onChange={(e) => onChange(k, e.target.value)}
      />
    </label>
  );
  return (
    <div className={cls.grid}>
      {field('bucket', S3.bucket, { ph: S3.bucketPh })}
      {field('prefix', S3.prefix, { opt: true, ph: S3.prefixPh })}
      {field('endpoint', S3.address, { ph: S3.addressPh, wide: true })}
      {field('region', S3.region, { opt: true })}
      <span />
      {field('accessKey', S3.access, { saved: savedKeys })}
      {field('secretKey', S3.secret, { type: 'password', saved: savedKeys })}
    </div>
  );
}
