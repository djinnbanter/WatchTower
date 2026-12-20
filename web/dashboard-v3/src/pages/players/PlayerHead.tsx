import { useState } from 'react';
import { avatarProxyUrl, headDataUri, isAvatarUuid, type AvatarGate } from './view';

type Props = {
  name: string;
  uuid: string;
  gate: AvatarGate;
  size: 'sm' | 'lg';
  /** Small heads carry the board's status dot. */
  state?: 'on' | 'cant' | 'off';
};

/**
 * The board's pixel head, drawn from the name. The real head from this server's /api/avatar/ route covers it only
 * once the server has said it serves heads; nothing is fetched from outside.
 */
export function PlayerHead({ name, uuid, gate, size, state }: Props) {
  const [failed, setFailed] = useState(false);
  const real = gate === 'on' && isAvatarUuid(uuid) && !failed;
  return (
    <span
      aria-hidden="true"
      className={`pl-head pl-head-${size}${state === 'off' ? ' pl-head-dim' : ''}`}
      style={{ backgroundImage: `url("${headDataUri(name)}")` }}
    >
      {real ? <img className="pl-head-img" src={avatarProxyUrl(uuid)} alt="" loading="lazy" onError={() => setFailed(true)} /> : null}
      {size === 'sm' && state ? <span className={`pl-dot pl-dot-${state}`} /> : null}
    </span>
  );
}
