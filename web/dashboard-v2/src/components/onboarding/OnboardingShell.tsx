import { useCallback, useEffect, useRef, useState } from 'react';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import { Plate } from '@/components/Plate';
import { MetaButton } from '@/components/ui/desk';
import {
  ACT_I_STEPS,
  ACT_II_STEPS,
  actForStep,
  canAdvanceDiscovery,
  discoveryPrevDisabled,
  footerPrimaryLabel,
  nextStep,
  parseOnboardingStepId,
  prevStep,
  showActIISkip,
  type OnboardingStepId,
} from '@/features/wizard/steps';
import {
  completeSetupWizard,
  patchSetupWizard,
  pauseSetupWizard,
  readSetupWizard,
} from '@/features/wizard/persist';
import {
  OnboardingDiscoveryStep,
  type DiscoveryFlag,
} from '@/components/onboarding/OnboardingDiscoveryStep';
import { OnboardingBackupsStep } from '@/components/onboarding/OnboardingBackupsStep';
import { OnboardingTotpStep } from '@/components/onboarding/OnboardingTotpStep';
import { OnboardingDeskStep } from '@/components/onboarding/OnboardingDeskStep';
import { OnboardingOptionsStep } from '@/components/onboarding/OnboardingOptionsStep';
import { OnboardingMapStep } from '@/components/onboarding/OnboardingMapStep';
import { OnboardingServerStep } from '@/components/onboarding/OnboardingServerStep';
import { cn } from '@/lib/utils';

function OnboardingOpenStep() {
  return (
    <div className="space-y-4">
      <div>
        <span className="wt-meta text-primary font-bold">All set</span>
        <h2 className="mt-1 wt-display text-xl">Open the desk</h2>
      </div>
      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        WatchTower keeps Watching and Scanning while the server runs. You don&apos;t need to run
        setup again. The sidebar is the map: Overview for <em>is it okay</em>, Issues for{' '}
        <em>what to fix next</em>.
      </p>
      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        You can reopen this tour later from{' '}
        <strong className="text-foreground font-semibold">Settings</strong>.
      </p>
    </div>
  );
}

function readInitialStep(): OnboardingStepId {
  const wiz = readSetupWizard();
  if (wiz?.stepId) return parseOnboardingStepId(wiz.stepId);
  if (typeof wiz?.stepIdx === 'number' && Number.isFinite(wiz.stepIdx)) {
    const idx = Math.max(0, Math.min(ACT_I_STEPS.length - 1, Math.trunc(wiz.stepIdx)));
    return ACT_I_STEPS[idx] ?? 'server';
  }
  return 'server';
}

function readInitialDiscovery(): DiscoveryFlag | undefined {
  const d = readSetupWizard()?.discovery;
  if (d === 'ok' || d === 'pending' || d === 'failed' || d === 'skipped') return d;
  return undefined;
}

function WatchTowerWordmark() {
  return (
    <span className="inline-flex items-center gap-2.5 leading-none">
      <img
        src="./assets/watchtower-icon-simple.png"
        alt=""
        width={26}
        height={26}
        className="block shrink-0"
      />
      <span className="wt-display text-[1.0625rem] tracking-tight">
        <span>Watch</span>
        <span className="text-primary">Tower</span>
      </span>
    </span>
  );
}

function StepDots({ step }: { step: OnboardingStepId }) {
  const act = actForStep(step);
  const steps = act === 1 ? ACT_I_STEPS : ACT_II_STEPS;
  const activeIdx = (steps as readonly OnboardingStepId[]).indexOf(step);

  return (
    <div className="flex items-center gap-1.5" aria-hidden>
      {steps.map((id, i) => (
        <span
          key={id}
          className={cn(
            'h-1.5 w-1.5 rounded-full transition-colors',
            i === activeIdx ? 'bg-primary' : 'bg-border',
          )}
        />
      ))}
    </div>
  );
}

function StepBody({
  step,
  onRegisterSave,
  discovery,
  discoveryRunning,
  onDiscoveryStatus,
  onBackupsReady,
  onOptionsReady,
  onTotpReady,
  onTotpCanSkip,
}: {
  step: OnboardingStepId;
  onRegisterSave: (fn: (() => Promise<boolean>) | null) => void;
  discovery: DiscoveryFlag | undefined;
  discoveryRunning: boolean;
  onDiscoveryStatus: (patch: { discovery?: DiscoveryFlag; running?: boolean }) => void;
  onBackupsReady: (ready: boolean) => void;
  onOptionsReady: (ready: boolean) => void;
  onTotpReady: (ready: boolean) => void;
  onTotpCanSkip: (canSkip: boolean) => void;
}) {
  switch (step) {
    case 'server':
      return <OnboardingServerStep />;
    case 'desk':
      return <OnboardingDeskStep />;
    case 'options':
      return (
        <OnboardingOptionsStep onRegisterSave={onRegisterSave} onReadyChange={onOptionsReady} />
      );
    case 'discovery':
      return (
        <OnboardingDiscoveryStep
          discovery={discovery}
          running={discoveryRunning}
          onStatus={onDiscoveryStatus}
        />
      );
    case 'backups':
      return <OnboardingBackupsStep onReadyChange={onBackupsReady} />;
    case 'totp':
      return (
        <OnboardingTotpStep onReadyChange={onTotpReady} onCanSkipChange={onTotpCanSkip} />
      );
    case 'map-overview':
      return <OnboardingMapStep beat="overview" />;
    case 'map-issues':
      return <OnboardingMapStep beat="issues" />;
    case 'map-rest':
      return <OnboardingMapStep beat="rest" />;
    case 'open':
      return <OnboardingOpenStep />;
    default:
      return <p className="font-mono text-sm text-muted-foreground">{step}</p>;
  }
}

export function OnboardingShell({ onFinished }: { onFinished: () => void }) {
  const [step, setStep] = useState<OnboardingStepId>(readInitialStep);
  const [discovery, setDiscovery] = useState<DiscoveryFlag | undefined>(readInitialDiscovery);
  const [discoveryRunning, setDiscoveryRunning] = useState(false);
  const [backupsReady, setBackupsReady] = useState(false);
  const [optionsReady, setOptionsReady] = useState(false);
  const [totpReady, setTotpReady] = useState(false);
  const [totpCanSkip, setTotpCanSkip] = useState(false);
  const [saveInFlight, setSaveInFlight] = useState(false);
  const beforeNextRef = useRef<(() => Promise<boolean>) | null>(null);

  useEffect(() => {
    if (step !== 'backups') setBackupsReady(false);
    if (step !== 'options') setOptionsReady(false);
    if (step !== 'totp') {
      setTotpReady(false);
      setTotpCanSkip(false);
    }
  }, [step]);

  const act = actForStep(step);

  const onDiscoveryStatus = useCallback(
    (patch: { discovery?: DiscoveryFlag; running?: boolean }) => {
      if (patch.discovery !== undefined) setDiscovery(patch.discovery);
      if (patch.running !== undefined) setDiscoveryRunning(patch.running);
    },
    [],
  );
  const showPrev = step !== 'server';
  const prevDisabled = step === 'discovery' && discoveryPrevDisabled(discoveryRunning);
  const nextDisabled =
    (step === 'discovery' && !canAdvanceDiscovery(discovery, discoveryRunning)) ||
    (step === 'backups' && !backupsReady) ||
    (step === 'options' && !optionsReady) ||
    (step === 'totp' && !totpReady) ||
    saveInFlight;
  const actSkip = showActIISkip(step);

  const go = useCallback((id: OnboardingStepId) => {
    setStep(id);
    pauseSetupWizard('step', 0, { stepId: id });
  }, []);

  const registerSave = useCallback((fn: (() => Promise<boolean>) | null) => {
    if (!fn) {
      beforeNextRef.current = null;
      return;
    }
    beforeNextRef.current = async () => {
      setSaveInFlight(true);
      try {
        return await fn();
      } finally {
        setSaveInFlight(false);
      }
    };
  }, []);

  const handlePrev = useCallback(() => {
    const prev = prevStep(step);
    if (prev) go(prev);
  }, [go, step]);

  const handleNext = useCallback(async () => {
    if (step === 'open') {
      completeSetupWizard({ discovery });
      onFinished();
      return;
    }
    if (step === 'discovery' && !canAdvanceDiscovery(discovery, discoveryRunning)) return;
    if (beforeNextRef.current) {
      const ok = await beforeNextRef.current();
      if (!ok) return;
    }
    const n = nextStep(step);
    if (!n) {
      completeSetupWizard({ discovery });
      onFinished();
      return;
    }
    go(n);
  }, [discovery, discoveryRunning, go, onFinished, step]);

  const handleSkipActII = useCallback(() => {
    completeSetupWizard({ skippedMap: true });
    onFinished();
  }, [onFinished]);

  const handleDeferBackups = useCallback(() => {
    patchSetupWizard({ backupsDeferred: true });
    const n = nextStep('backups');
    if (n) go(n);
  }, [go]);

  const handleDeferTotp = useCallback(() => {
    patchSetupWizard({ totpDeferred: true });
    const n = nextStep('totp');
    if (n) go(n);
  }, [go]);

  return (
    <div className="flex min-h-dvh flex-col bg-background text-foreground">
      <Plate className="flex min-h-dvh flex-1 flex-col border-0 rounded-none">
        <header className="border-b border-border bg-[color:var(--wt-bg3)] px-6 py-4">
          <div className="mx-auto flex max-w-[40rem] flex-col gap-3">
            <WatchTowerWordmark />
            <div className="flex items-center justify-between gap-4">
              <p className="wt-meta text-xs text-muted-foreground">Act {act} of II</p>
              <StepDots step={step} />
            </div>
          </div>
        </header>

        <main className="flex flex-1 items-start px-6 py-8">
          <div className="mx-auto w-full max-w-[40rem]">
            <StepBody
              step={step}
              onRegisterSave={registerSave}
              discovery={discovery}
              discoveryRunning={discoveryRunning}
              onDiscoveryStatus={onDiscoveryStatus}
              onBackupsReady={setBackupsReady}
              onOptionsReady={setOptionsReady}
              onTotpReady={setTotpReady}
              onTotpCanSkip={setTotpCanSkip}
            />
          </div>
        </main>

        <footer className="border-t border-border bg-[color:var(--wt-bg3)] px-6 py-3">
          <div className="mx-auto flex max-w-[40rem] items-center justify-between gap-4">
            <div className="min-w-0">
              {step === 'backups' ? (
                <button
                  type="button"
                  onClick={handleDeferBackups}
                  className="font-mono text-xs text-muted-foreground hover:text-foreground cursor-pointer"
                >
                  Set up backups later
                </button>
              ) : step === 'totp' && totpCanSkip ? (
                <button
                  type="button"
                  onClick={handleDeferTotp}
                  className="font-mono text-xs text-muted-foreground hover:text-foreground cursor-pointer"
                >
                  Skip 2FA for now
                </button>
              ) : actSkip ? (
                <button
                  type="button"
                  onClick={handleSkipActII}
                  className="font-mono text-xs text-muted-foreground hover:text-foreground cursor-pointer"
                >
                  Skip map tour
                </button>
              ) : (
                <span aria-hidden className="inline-block w-px" />
              )}
            </div>

            <div className="flex items-center gap-2">
              {showPrev ? (
                <MetaButton
                  type="button"
                  onClick={handlePrev}
                  disabled={prevDisabled}
                  className="text-xs"
                >
                  <ChevronLeft size={14} className="mr-1 inline" />
                  Previous
                </MetaButton>
              ) : null}
              <MetaButton
                type="button"
                onClick={() => void handleNext()}
                disabled={nextDisabled}
                className={cn(
                  'text-xs',
                  step === 'open' && 'bg-primary text-primary-foreground font-semibold',
                )}
              >
                {footerPrimaryLabel(step)}
                {step !== 'open' ? <ChevronRight size={14} className="ml-1 inline" /> : null}
              </MetaButton>
            </div>
          </div>
        </footer>
      </Plate>
    </div>
  );
}
