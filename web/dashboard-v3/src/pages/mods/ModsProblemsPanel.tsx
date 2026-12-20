import { Disclosure } from '../../kit/Disclosure';
import { Panel } from '../../kit/Panel';
import { EmptyState } from '../../kit/States';
import { ModsAdvancedTools } from './ModsAdvancedTools';
import { ProblemRowList } from './ProblemCards';
import { ProblemsHeader } from './ProblemsHeader';
import { problemRowOf, type ProblemsBoard } from './problemsView';
import type {
  ModForensicsClassResult,
  ModForensicsCorruptResult,
  ModForensicsPackageResult,
  ModForensicsStatus,
} from './modsTypes';
import type { ModCapabilities } from './view';
import './mods-panels.css';
import './mods-problems.css';

export type ModsProblemsPanelProps = {
  board: ProblemsBoard;
  caps: ModCapabilities;
  rescanBusy?: boolean;
  rescanError?: string;
  ackBusyKey?: string | null;
  ackError?: { key: string; message: string } | null;
  onSelectMod: (modId: string) => void;
  onRescanLogs: () => void;
  onAckIssue: (issueKey: string, reviewed: boolean) => void;
  forensicsStatus?: ModForensicsStatus;
  onFindClass?: (className: string, includeNested: boolean) => Promise<ModForensicsClassResult>;
  onFindPackage?: (pkg: string) => Promise<ModForensicsPackageResult>;
  onScanCorrupt?: () => Promise<ModForensicsCorruptResult>;
};

/** Mods > Problems: header counts, one card per mod, safe cards folded, advanced tools folded. */
export function ModsProblemsPanel({
  board,
  caps,
  rescanBusy = false,
  rescanError,
  ackBusyKey = null,
  ackError = null,
  onSelectMod,
  onRescanLogs,
  onAckIssue,
  forensicsStatus,
  onFindClass,
  onFindPackage,
  onScanCorrupt,
}: ModsProblemsPanelProps) {
  const list = { caps, ackBusyKey, ackError, onSelectMod, onAckIssue };
  const attention = board.needs.length + board.look.length;
  const safeGroup = board.groups.find((g) => g.id === 'safe') ?? null;
  const noRows = attention === 0 && board.safe.length === 0 && board.reviewed.length === 0;

  return (
    <div className="md-stack">
      <Panel flush title="Problems" note={attention > 0 ? `${attention} to look at` : 'Nothing to do'}>
        <ProblemsHeader
          summary={board.summary}
          caps={caps}
          rescanBusy={rescanBusy}
          rescanError={rescanError}
          onRescan={onRescanLogs}
        />

        {board.groups
          .filter((g) => g.id !== 'safe')
          .map((g) => (
            <section key={g.id} aria-label={g.title}>
              <h4 className="mp-section">
                {g.title} <span className="mp-section-count">{g.rows.length}</span>
              </h4>
              <ProblemRowList rows={g.rows} sharedSteps={g.sharedSteps} {...list} />
            </section>
          ))}

        {attention === 0 && !noRows ? (
          <EmptyState title="Nothing needs you">
            Every mod message in the latest scan is safe to ignore.
          </EmptyState>
        ) : null}

        {noRows ? (
          <EmptyState title="No mod errors">
            WatchTower found no mod errors or warnings in the current scan.
          </EmptyState>
        ) : null}

        {safeGroup ? (
          <div className="mp-fold">
            <Disclosure summary={`Safe to ignore (${safeGroup.rows.length})`}>
              <p className="md-muted-note mp-fold-note">
                These mods log errors that do no harm. The game skips what it cannot load.
              </p>
              <ProblemRowList rows={safeGroup.rows} sharedSteps={safeGroup.sharedSteps} {...list} />
            </Disclosure>
          </div>
        ) : null}

        {board.reviewed.length > 0 ? (
          <div className="mp-fold">
            <Disclosure summary={`Marked as seen (${board.reviewed.length})`}>
              <ProblemRowList rows={board.reviewed.map(problemRowOf)} {...list} />
            </Disclosure>
          </div>
        ) : null}
      </Panel>

      <ModsAdvancedTools
        caps={caps}
        onSelectMod={onSelectMod}
        forensicsStatus={forensicsStatus}
        onFindClass={onFindClass}
        onFindPackage={onFindPackage}
        onScanCorrupt={onScanCorrupt}
      />
    </div>
  );
}
