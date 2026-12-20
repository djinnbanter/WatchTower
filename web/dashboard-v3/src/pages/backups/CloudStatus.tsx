import { Link } from 'wouter';
import { Tag } from '../../kit/Tag';
import type { CloudRow } from './view';

/** What the last cloud check found: a tag, the sentences, and a link when there is a next step. Used by Backups and Settings. */
export function CloudStatus({ row }: { row: CloudRow }) {
  return (
    <div className="bk-cloud-status">
      <p>
        <Tag tone={row.tone}>{row.tag}</Tag>
      </p>
      {row.lines.map((l) => (
        <p key={l} className="bk-body">
          {l}
        </p>
      ))}
      {row.link ? (
        <Link href={row.link.href} className="bk-link">
          {row.link.text}
        </Link>
      ) : null}
    </div>
  );
}
