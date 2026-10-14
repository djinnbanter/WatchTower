import { useCallback, useEffect, useState, type JSX } from 'react';
import { useMutation, useQuery } from '@tanstack/react-query';
import { CheckCircle2, Shield } from 'lucide-react';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import {
  BIND_EXPOSED_COPY,
  BIND_WIKI_SLUG,
  shouldShowBindWarning,
} from '@/app/bind-warning';
import { useCanWrite, VIEW_ONLY_TITLE } from '@/app/permissions';
import { useSessionStore } from '@/app/session-store';
import { patchSetupWizard } from '@/features/wizard/persist';
import { MetaButton } from '@/components/ui/desk';
import { asRecord, cn, str, totpQrSrc } from '@/lib/utils';

export type OnboardingTotpStepProps = {
  onReadyChange: (ready: boolean) => void;
  onCanSkipChange: (canSkip: boolean) => void;
};

export function OnboardingTotpStep({
  onReadyChange,
  onCanSkipChange,
}: OnboardingTotpStepProps): JSX.Element {
  const session = useSessionStore((s) => s.session);
  const canWrite = useCanWrite();
  const totpEnabled = !!(session?.totp_enabled || session?.totpEnabled);

  const configQ = useQuery({
    queryKey: keys.config,
    queryFn: api.config,
    retry: false,
  });
  const search = typeof window !== 'undefined' ? window.location.search : '';
  const showBind = shouldShowBindWarning(
    configQ.data && typeof configQ.data === 'object' ? configQ.data : null,
    search,
  );

  const [totpStep, setTotpStep] = useState<'idle' | 'qr' | 'codes'>('idle');
  const [qrData, setQrData] = useState<Record<string, unknown> | null>(null);
  const [totpCode, setTotpCode] = useState('');
  const [totpError, setTotpError] = useState<string | null>(null);
  const [recoveryCodes, setRecoveryCodes] = useState<string[]>([]);
  const [localTotpOn, setLocalTotpOn] = useState(totpEnabled);
  const [savedCodesChecked, setSavedCodesChecked] = useState(false);
  const qrSrc = totpQrSrc(qrData);

  useEffect(() => {
    setLocalTotpOn(totpEnabled);
  }, [totpEnabled]);

  const reportReady = useCallback(
    (ready: boolean) => {
      onReadyChange(ready);
    },
    [onReadyChange],
  );

  useEffect(() => {
    if (totpEnabled) {
      reportReady(true);
      return;
    }
    if (totpStep === 'codes' && savedCodesChecked) {
      reportReady(true);
      return;
    }
    reportReady(false);
  }, [totpEnabled, totpStep, savedCodesChecked, reportReady]);

  useEffect(() => {
    const enrolled = totpEnabled || localTotpOn;
    const canSkip = !enrolled && (totpStep === 'idle' || totpStep === 'qr');
    onCanSkipChange(canSkip);
  }, [totpEnabled, localTotpOn, totpStep, onCanSkipChange]);

  const totpSetupMutation = useMutation({
    mutationFn: () => api.totpSetup(),
    onSuccess: (res) => {
      setQrData(asRecord(res));
      setTotpStep('qr');
      setTotpError(null);
    },
    onError: (err: unknown) => {
      setTotpError(
        err instanceof Error ? err.message.replace(/^\d+\s+\S+:\s*/, '') : 'Setup failed.',
      );
    },
  });

  const totpConfirmMutation = useMutation({
    mutationFn: () => api.totpConfirm(totpCode),
    onSuccess: (res) => {
      const body = asRecord(res);
      const codes = body.recovery_codes;
      setRecoveryCodes(
        Array.isArray(codes) ? codes.filter((c): c is string => typeof c === 'string') : [],
      );
      setTotpStep('codes');
      setLocalTotpOn(true);
      setTotpError(null);
      patchSetupWizard({ totpDeferred: false });
      const current = useSessionStore.getState().session;
      if (current) {
        useSessionStore.getState().setGate('none', { ...current, totp_enabled: true });
      }
    },
    onError: (err: unknown) => {
      setTotpError(
        err instanceof Error
          ? err.message.replace(/^\d+\s+\S+:\s*/, '')
          : 'Confirmation failed.',
      );
    },
  });

  return (
    <div className="space-y-5">
      <div>
        <span className="wt-meta text-primary font-bold">Secure your account</span>
        <h2 className="mt-1 wt-display text-xl">Turn on two-factor authentication</h2>
      </div>

      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        Protect sign-in with Google Authenticator, 1Password, or any TOTP app. You can skip now and
        finish in Settings later.
      </p>

      {showBind ? (
        <p className="font-mono text-xs text-muted-foreground leading-relaxed">
          {BIND_EXPOSED_COPY}{' '}
          <a
            className="text-primary underline"
            href={`?tab=docs&wiki=${encodeURIComponent(BIND_WIKI_SLUG)}`}
          >
            Security and Access
          </a>
        </p>
      ) : null}

      <div className="border border-border bg-[color:var(--wt-bg0)] p-4 space-y-4 font-mono text-xs">
        <div className="flex items-center justify-between border-b border-border pb-2">
          <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
            <Shield size={15} className="text-primary" /> Two-factor authentication
          </h3>
          <span
            className={cn(
              'border px-2 py-0.5 text-[0.68rem] uppercase tracking-wide',
              localTotpOn || totpEnabled
                ? 'border-[color:var(--wt-ok)] text-[color:var(--wt-ok)]'
                : 'border-border text-muted-foreground',
            )}
          >
            {localTotpOn || totpEnabled ? 'On' : 'Off'}
          </span>
        </div>

        {totpEnabled ? (
          <p className="text-muted-foreground leading-relaxed">
            2FA is on. Use your app when signing in.
          </p>
        ) : totpStep === 'idle' ? (
          <MetaButton
            type="button"
            onClick={() => totpSetupMutation.mutate()}
            disabled={totpSetupMutation.isPending || !canWrite}
            title={canWrite ? undefined : VIEW_ONLY_TITLE}
            className="text-xs"
          >
            {totpSetupMutation.isPending ? 'Setting up…' : 'Set up two-factor authentication'}
          </MetaButton>
        ) : null}

        {totpStep === 'qr' && !totpEnabled ? (
          <div className="space-y-3">
            {qrSrc ? (
              <img
                src={qrSrc}
                alt="TOTP QR code"
                width={128}
                height={128}
                className="border border-border bg-card"
              />
            ) : null}
            {str(qrData?.secret) ? (
              <p className="text-[0.68rem] text-muted-foreground">
                Manual key:{' '}
                <code className="bg-card px-2 py-0.5 border border-border text-foreground">
                  {str(qrData?.secret)}
                </code>
              </p>
            ) : null}
            <div className="pt-2 border-t border-border space-y-2">
              <label className="block text-muted-foreground text-[0.68rem]">
                Confirm 6-digit authenticator code
              </label>
              <div className="flex items-center gap-2">
                <input
                  type="text"
                  inputMode="numeric"
                  maxLength={6}
                  value={totpCode}
                  onChange={(e) => setTotpCode(e.target.value.replace(/\D/g, ''))}
                  placeholder="123456"
                  className="h-8 w-28 border border-border bg-card px-3 text-foreground font-mono text-center tracking-widest focus:border-primary focus:outline-none"
                />
                <MetaButton
                  type="button"
                  onClick={() => totpConfirmMutation.mutate()}
                  disabled={
                    totpConfirmMutation.isPending || totpCode.trim().length < 6 || !canWrite
                  }
                  title={canWrite ? undefined : VIEW_ONLY_TITLE}
                  className="text-xs"
                >
                  {totpConfirmMutation.isPending ? 'Verifying…' : 'Verify & enable'}
                </MetaButton>
              </div>
            </div>
          </div>
        ) : null}

        {totpStep === 'codes' ? (
          <div className="space-y-3">
            <p className="text-[color:var(--wt-ok)] text-[0.68rem] flex items-center gap-1 font-bold">
              <CheckCircle2 size={12} /> Two-factor authentication enabled.
            </p>
            {recoveryCodes.length > 0 ? (
              <div className="space-y-2">
                <p className="text-[0.68rem] text-muted-foreground">
                  Save these recovery codes somewhere safe. Each works once if you lose your
                  authenticator.
                </p>
                <code className="block bg-card border border-border p-2 text-[0.65rem] whitespace-pre-wrap">
                  {recoveryCodes.join('\n')}
                </code>
                <label className="flex items-start gap-2 cursor-pointer pt-1">
                  <input
                    type="checkbox"
                    checked={savedCodesChecked}
                    onChange={(e) => setSavedCodesChecked(e.target.checked)}
                    className="mt-0.5 rounded-none h-4 w-4"
                  />
                  <span className="text-foreground">I saved these</span>
                </label>
              </div>
            ) : null}
          </div>
        ) : null}

        {totpError ? <p className="text-[color:var(--wt-danger)] text-[0.68rem]">{totpError}</p> : null}
      </div>
    </div>
  );
}
