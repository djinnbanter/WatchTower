/**
 * Stage 8 mocks: the setup wizard record and the first check (discovery). `handleStage8` answers a route or returns
 * undefined, the same way handleStage7 does. Java: J/http/routes/OnboardingRoutes.java (wizard :105-145, discovery
 * start and status), InitialDiscoveryRunner.java (stage ids and labels). Time is Sat 31 Oct 2026 21:46 UTC.
 */
import type { MockReq, MockRes, S7User } from './mock-stage7';

type Body = Record<string, unknown>;

export type Stage8Ctx = { user: S7User | null; fullyAuthed: boolean; state: Stage8State };
export type Stage8State = {
  /** The saved wizard record, or null when the file is cleared. */
  wizard: Body | null;
  run: { startedAt: number; fails: boolean } | null;
};

/** The wizard file the sample server ends up with: setup finished on the morning of 31 Oct. */
const SEEDED_RECORD: Body = {
  completed: true,
  completedAt: Date.parse('2026-10-31T08:14:00Z'),
  stepId: 'review',
  discovery: 'ok',
  baselineDays: 7,
};

export function createStage8State(): Stage8State {
  return { wizard: { ...SEEDED_RECORD }, run: null };
}

// Java sends these ids and labels (InitialDiscoveryRunner.java:48-62), one stage at a time.
const STAGES: Array<{ id: string; label: string; at: number }> = [
  { id: 'window', label: 'Computing time window', at: 0 },
  { id: 'collect', label: 'Collecting logs, crashes, mods, host metrics', at: 800 },
  { id: 'analyze', label: 'Analyzing health and crashes', at: 1800 },
  { id: 'enrich', label: 'Enriching incidents and scorecard', at: 3000 },
  { id: 'write', label: 'Writing facts and brief', at: 4000 },
  { id: 'finalize', label: 'Saving state and ops cache', at: 5000 },
];
const DONE_AT = 6000;
const FAIL_AT = 2400;
const FAIL_MESSAGE = 'WatchTower could not read the logs folder. Check that the server can open it, then try again.';
const COUNTS = { logs: 1284, crashes: 3, jars: 146, active_issues: 3 };
const WIZARD_LIMIT = 16384;

let clock: () => number = () => Date.now();
let failNext = false;

/** Test hook: a fixed clock for the discovery walk. Pass null to go back to the real one. */
export function setStage8Clock(fn: (() => number) | null): void {
  clock = fn ?? (() => Date.now());
}
/** Test hook: the next discovery run stops at analyze with success false and a plain message. No URL flag. */
export function failNextDiscovery(): void {
  failNext = true;
}

const ok = (body: unknown, status = 200): MockRes => ({ status, body });
const fail = (status: number, error: string, message?: string): MockRes => ({ status, body: message ? { error, message } : { error } });

function running(run: NonNullable<Stage8State['run']>, now: number): boolean {
  const gone = now - run.startedAt;
  return run.fails ? gone < FAIL_AT : gone < DONE_AT;
}

const BAD_STATE = 'Setup progress must be an object, or null to start over.';

function wizardGet(_r: MockReq, c: Stage8Ctx): MockRes {
  return ok(c.state.wizard === null ? { saved: false } : { saved: true, state: c.state.wizard });
}

function wizardPost(r: MockReq, c: Stage8Ctx): MockRes {
  const state = r.body.state;
  if (Buffer.byteLength(JSON.stringify(r.body)) > WIZARD_LIMIT) return fail(400, 'bad_request', BAD_STATE);
  if (state === null) c.state.wizard = null;
  else if (typeof state === 'object' && !Array.isArray(state)) c.state.wizard = state as Body;
  else return fail(400, 'bad_request', BAD_STATE);
  return ok({ ok: true });
}

function discoveryStart(_r: MockReq, c: Stage8Ctx): MockRes {
  const now = clock();
  const run = c.state.run;
  if (run && running(run, now)) return ok({ status: 'already_running', running: true }, 409);
  c.state.run = { startedAt: now, fails: failNext };
  failNext = false;
  return ok({ status: 'started', running: true, message: 'The first check has started.' }, 202);
}

function discoveryStatus(_r: MockReq, c: Stage8Ctx): MockRes {
  const run = c.state.run;
  if (!run) return ok({ running: false });
  const now = clock();
  const gone = now - run.startedAt;
  const iso = (ms: number) => new Date(ms).toISOString().replace(/\.\d{3}Z$/, 'Z');
  if (running(run, now)) {
    const stage = [...STAGES].reverse().find((s) => gone >= s.at)!;
    return ok({ running: true, stage: stage.id, stage_label: stage.label, elapsed_ms: gone });
  }
  if (run.fails) {
    return ok({
      running: false,
      success: false,
      stage: 'analyze',
      stage_label: STAGES[2]!.label,
      message: FAIL_MESSAGE,
      elapsed_ms: FAIL_AT,
    });
  }
  return ok({
    running: false,
    success: true,
    stage: 'done',
    stage_label: 'Done',
    elapsed_ms: DONE_AT,
    counts: { ...COUNTS },
    last_run: { started_at: iso(run.startedAt), finished_at: iso(run.startedAt + DONE_AT), duration_ms: DONE_AT },
  });
}

type Spec = { owner: boolean; run: (r: MockReq, c: Stage8Ctx) => MockRes };
const ROUTES: Record<string, Spec> = {
  'GET /api/onboarding/wizard': { owner: true, run: wizardGet },
  'POST /api/onboarding/wizard': { owner: true, run: wizardPost },
  'POST /api/onboarding/discovery/start': { owner: false, run: discoveryStart },
  'GET /api/onboarding/discovery/status': { owner: false, run: discoveryStatus },
};

export function stage8Handles(method: string, pathname: string): boolean {
  return `${method} ${pathname}` in ROUTES || (method === 'GET' && pathname.startsWith('/api/avatar/'));
}

export function handleStage8(req: MockReq, ctx: Stage8Ctx): MockRes | undefined {
  // Player heads: PLAYER_AVATARS is off in the story (outbound.json), so Java answers 403 turned_off for every head (OutboundRoutes.java:113).
  if (req.method === 'GET' && req.pathname.startsWith('/api/avatar/')) {
    if (!ctx.user || !ctx.fullyAuthed) return fail(401, 'session_expired', 'Session expired, sign in again');
    return fail(403, 'turned_off', 'Turned off in Internet use');
  }
  const spec = ROUTES[`${req.method} ${req.pathname}`];
  if (!spec) return undefined;
  const u = ctx.user;
  if (!u || !ctx.fullyAuthed) return fail(401, 'session_expired', 'Session expired, sign in again');
  if (spec.owner && u.role !== 'owner') return fail(403, 'owner_required', 'Only the owner can do this.');
  return spec.run(req, ctx);
}
