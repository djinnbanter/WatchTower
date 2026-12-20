import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { navigate } from 'wouter/use-browser-location';
import { Link } from 'wouter';
import { useSearch } from 'wouter/use-browser-location';
import { getJson, postJson } from '../../api/client';
import { KEYS, afterSetupWrite } from '../../api/keys';
import { hrefFor, settingsParams } from '../../app/pages';
import type { WireConfig, WireSettings, WireUpdateCheck } from '../../api/wire.gen';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import type { StorageDoc } from '../../storage/storage-view';
import { RELAUNCH_NOTE, relaunchBody } from '../setup/setupView';
import { RulebookBlock } from './RulebookBlock';
import { aboutFocusesRulebook, actionBody } from './rulebookView';
import { settingsWriteError } from './settingsView';
import { ABOUT_PARAGRAPH, aboutFacts, bindNote, updateLine } from './pageModel';
import AboutCards from './about/AboutCards';
import { hostFact } from './about/aboutView';
import { hostOf } from './hostChoice';
import './settings.css';

type Props = { config?: Partial<WireConfig> | null; settings?: Partial<WireSettings> | null; storage?: StorageDoc | null };

/**
 * Settings, About: WatchTower's version and release check, this server, the rulebook, and the privacy paragraph. The
 * state and both checks live here (Check now for WatchTower's release in its card, and the rulebook's own on its card); AboutCards lays them out.
 */
export default function AboutPanel({ config, settings, storage }: Props) {
  const q = useQuery({ queryKey: KEYS.updateCheck, queryFn: () => getJson<WireUpdateCheck>('/api/update/check'), retry: false, staleTime: 60_000 });
  const line = updateLine(q.data, q.isError);
  const bind = bindNote(config, settings?.dashboard_port);
  const { session } = useSession();
  const focusName = settingsParams(useSearch()).focus;
  const focusRulebook = aboutFocusesRulebook(focusName);
  const qc = useQueryClient();
  const canRulebook = session?.role === 'owner' || session?.role === 'admin';
  /** The rulebook's Check now. The answer lands in the card's meta line through the refetched rulebook. */
  const checkRulebook = useMutation({
    mutationFn: () => postJson<unknown>('/api/rulebook/update', actionBody('check')),
    onSettled: () => {
      for (const queryKey of [KEYS.rulebook, KEYS.rulebookRules, KEYS.overviewMeta, KEYS.settings]) void qc.invalidateQueries({ queryKey });
    },
  });
  const checking = q.isFetching;
  const [again, setAgain] = useState<{ busy: boolean; error: string }>({ busy: false, error: '' });
  const runAgain = async () => {
    setAgain({ busy: true, error: '' });
    try {
      await postJson('/api/onboarding/wizard', relaunchBody());
    } catch (e) {
      setAgain({ busy: false, error: settingsWriteError(e) });
      return;
    }
    await afterSetupWrite(qc);
    setAgain({ busy: false, error: '' });
    navigate('?setup=1');
  };
  const version = config?.mod_version || 'unknown';
  const urls = q.data?.urls;

  const checkButton = (
    <Button kind="ghost" small disabled={checking} onClick={() => void q.refetch()}>
      {checking ? 'Checking…' : 'Check now'}
    </Button>
  );
  const rulebook = (
    <RulebookBlock
      focus={focusRulebook}
      openAdvanced={focusName === 'pin'}
      check={canRulebook ? { run: () => checkRulebook.mutate(), pending: checkRulebook.isPending, error: checkRulebook.error ? settingsWriteError(checkRulebook.error) : '' } : undefined}
    />
  );
  const setupAgain =
    session?.role === 'owner' ? (
      <div className="ab-setup">
        <p className="ab-setup-row">
          <span>{RELAUNCH_NOTE}</span>
          <Button kind="ghost" small disabled={again.busy} onClick={() => void runAgain()}>
            {again.busy ? 'Working…' : 'Run setup again'}
          </Button>
        </p>
        {again.error ? (
          <p className="st-warn" role="alert">
            {again.error}
          </p>
        ) : null}
      </div>
    ) : null;
  const footer = (
    <footer className="st-about-foot">
      <p className="st-para">
        {ABOUT_PARAGRAPH}{' '}
        <Link href={hrefFor('docs', { wiki: 'On-disk-Files' })} className="st-link">
          What WatchTower writes and sends
        </Link>
      </p>
      <p className="st-source">
        Source code and releases:{' '}
        <a className="st-link" href={urls?.github ?? 'https://github.com/djinnbanter/WatchTower'} target="_blank" rel="noreferrer">
          GitHub
        </a>
        {' and '}
        <a className="st-link" href={urls?.modrinth ?? q.data?.modrinth_url ?? 'https://modrinth.com'} target="_blank" rel="noreferrer">
          Modrinth
        </a>
        .
      </p>
    </footer>
  );

  const parts = {
    version,
    checking,
    updateLine: line,
    checkButton,
    rulebook,
    facts: aboutFacts({ config, settings, storage }).map((f) =>
      f.k === 'Host panel' ? { ...f, v: hostFact(hostOf(settings?.host), (settings?.panel_display_name || settings?.panel || '').trim()) } : f,
    ),
    bind,
    setupAgain,
    footer,
  };
  return <AboutCards {...parts} />;
}
