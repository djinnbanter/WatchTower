export const TOAST_MAX = 3;
export const TOAST_LIFE_MS = 6000;
export const TOAST_UNDO_LIFE_MS = 10000;

export type ToastInput = { id: string; text: string; undo?: () => void };
export type ToastItem = ToastInput & { expiresAt: number };
export type ToastState = { items: ToastItem[]; held: boolean };

export type ToastAction =
  | { type: 'show'; toast: ToastInput; now: number }
  | { type: 'dismiss'; id: string }
  | { type: 'expire'; now: number }
  | { type: 'hold' }
  | { type: 'release'; now: number };

export const EMPTY_TOASTS: ToastState = { items: [], held: false };

export function toastLife(toast: ToastInput): number {
  return toast.undo ? TOAST_UNDO_LIFE_MS : TOAST_LIFE_MS;
}

/** The host only needs a timer while something can expire. */
export function shouldTick(state: ToastState): boolean {
  return !state.held && state.items.length > 0;
}

export function toastReducer(state: ToastState, action: ToastAction): ToastState {
  switch (action.type) {
    case 'show': {
      const next = { ...action.toast, expiresAt: action.now + toastLife(action.toast) };
      return { ...state, items: [...state.items.filter((t) => t.id !== next.id), next].slice(-TOAST_MAX) };
    }
    case 'dismiss': {
      // The focused button unmounts without a blur event, so a dismiss always ends the hold.
      return { items: state.items.filter((t) => t.id !== action.id), held: false };
    }
    case 'expire': {
      if (state.held) return state;
      const items = state.items.filter((t) => t.expiresAt > action.now);
      return items.length === state.items.length ? state : { items, held: false };
    }
    case 'hold':
      return state.items.length === 0 ? state : { ...state, held: true };
    case 'release':
      return { items: state.items.map((t) => ({ ...t, expiresAt: action.now + toastLife(t) })), held: false };
    default:
      return state;
  }
}
