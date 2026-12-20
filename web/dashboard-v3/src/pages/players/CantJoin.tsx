import { useState } from 'react';
import { Link } from 'wouter';
import { hrefFor } from '../../app/pages';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { Table } from '../../kit/Table';
import { Tag } from '../../kit/Tag';
import { copyText } from '../../lib/copyText';
import { modSub, type CantJoinView } from './view';

/** "Why they can't join": the Join clinic answer for one player, in the board's order. */
export function CantJoin({ view, name }: { view: CantJoinView; name: string }) {
  const [copied, setCopied] = useState(false);

  async function copy() {
    const outcome = await copyText(view.message);
    if (outcome === 'copied') {
      setCopied(true);
    }
  }

  return (
    <section aria-labelledby="pl-cj-h" className="pl-cj">
      <div className="pl-cj-head">
        <h3 id="pl-cj-h" className="pl-cj-title">Why they can't join</h3>
        {view.tags.map((t) => (
          <Tag key={t.label} tone={t.tone}>{t.label}</Tag>
        ))}
      </div>
      <p className="pl-cj-verdict">{view.verdict}</p>
      <p className="pl-cj-when">{view.when}</p>

      {view.rows.length > 0 ? (
        <div className="pl-vt">
          <Table
            caption={`Mod versions, server against ${name}`}
            rows={view.rows}
            rowKey={(m) => `${m.flag}-${m.mod}`}
            columns={[
              { key: 'mod', header: 'Mod', render: (m) => (<>{m.mod}{m.id ? <span className="pl-vt-id"> {m.id}</span> : null}<span className="pl-vt-sub">{modSub(name, m)}</span></>) },
              { key: 'server', header: 'Server has', render: (m) => m.server },
              { key: 'theirs', header: 'They have', render: (m) => (<>{m.theirs} <Tag tone={m.flag === 'Extra' ? 'neutral' : 'needs'}>{m.flag}</Tag></>) },
            ]}
          />
          {view.rest ? <p className="pl-vt-rest">{view.rest}</p> : null}
        </div>
      ) : view.rest ? (
        <p className="pl-vt-rest pl-vt-rest-alone">{view.rest}</p>
      ) : null}

      <ol className="pl-steps">
        <li>
          <span aria-hidden="true" className="pl-step pl-step-on">1</span>
          <div className="pl-step-body">
            <p className="pl-step-title">Send them this message</p>
            {view.message ? (
              <>
                <pre className="pl-msg">{view.message}</pre>
                <div className="pl-copyrow">
                  <Button kind="ghost" small onClick={() => void copy()}>{copied ? 'Copied' : 'Copy message'}</Button>
                  <span role="status" className="pl-copynote">
                    {copied ? 'Copied. Paste it into Discord or a DM.' : 'Paste it wherever you talk to them.'}
                  </span>
                </div>
              </>
            ) : (
              <p className="pl-msg-none">WatchTower did not build a message for {name} this time.</p>
            )}
          </div>
        </li>
        <li>
          <span aria-hidden="true" className="pl-step">2</span>
          <p className="pl-step2">{view.step2}</p>
        </li>
      </ol>

      <div className="pl-cj-foot">
        {view.log ? (
          <Disclosure summary="What the server log said">
            <pre className="pl-log">{view.log}</pre>
          </Disclosure>
        ) : (
          <span />
        )}
        <Link href={hrefFor('issues')} className="pl-link">Also open in Issues</Link>
      </div>
    </section>
  );
}

