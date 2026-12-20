import { createContext, useCallback, useContext, useEffect, useMemo, useReducer } from 'react';
import type { ReactNode } from 'react';
import { Button } from './Button';
import { EMPTY_TOASTS, shouldTick, toastReducer } from './toastState';
import type { ToastInput } from './toastState';

type ToastApi = { show: (toast: ToastInput) => void; dismiss: (id: string) => void };

const ToastContext = createContext<ToastApi>({ show: () => {}, dismiss: () => {} });

export function useToast(): ToastApi {
  return useContext(ToastContext);
}

export function ToastProvider({ children }: { children: ReactNode }) {
  const [state, dispatch] = useReducer(toastReducer, EMPTY_TOASTS);
  const toasts = state.items;

  const show = useCallback((toast: ToastInput) => dispatch({ type: 'show', toast, now: Date.now() }), []);
  const dismiss = useCallback((id: string) => dispatch({ type: 'dismiss', id }), []);
  const api = useMemo(() => ({ show, dismiss }), [show, dismiss]);

  const ticking = shouldTick(state);
  useEffect(() => {
    if (!ticking) return;
    const timer = window.setInterval(() => dispatch({ type: 'expire', now: Date.now() }), 500);
    return () => window.clearInterval(timer);
  }, [ticking]);

  const hold = () => dispatch({ type: 'hold' });
  const release = () => dispatch({ type: 'release', now: Date.now() });

  return (
    <ToastContext.Provider value={api}>
      {children}
      <div
        className="k-toasts"
        role="status"
        aria-live="polite"
        onMouseEnter={() => hold()}
        onMouseLeave={release}
        onFocus={() => hold()}
        onBlur={(e) => {
          if (!e.currentTarget.contains(e.relatedTarget as Node | null)) release();
        }}
      >
        {toasts.map((t) => (
          <div key={t.id} className="k-toast">
            <span className="k-toast-text">{t.text}</span>
            {t.undo && (
              <Button
                kind="ghost"
                small
                onClick={() => {
                  t.undo?.();
                  dismiss(t.id);
                }}
              >
                Undo
              </Button>
            )}
            <button type="button" className="k-toast-close" aria-label="Dismiss" onClick={() => dismiss(t.id)}>
              <span aria-hidden="true">&times;</span>
            </button>
          </div>
        ))}
      </div>
    </ToastContext.Provider>
  );
}
