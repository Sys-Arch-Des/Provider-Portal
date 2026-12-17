// Style E toasts (FE-M01, Figma "Style E/Toast" 4:69) on top of the headless useToastQueue. <ToastProvider> (in app/AppProviders) renders the
// region once; any page calls useToast().show({ message, tone }). The region is a polite live region, and a
// danger toast is an alert, so screen readers announce both without moving focus. A toast does not close by
// itself while the pointer is on it or focus is inside it, so its action can always be reached.
import { createContext, useContext, useMemo, type FocusEvent, type ReactNode } from 'react';
import { useToastQueue, type Toast, type ToastInput, type UseToastQueueOptions } from '../headless/useToastQueue';

export interface ToastApi {
  show: (toast: ToastInput) => number;
  dismiss: (id: number) => void;
}

const ToastContext = createContext<ToastApi | null>(null);

export interface ToastProviderProps extends UseToastQueueOptions {
  children?: ReactNode;
}

export function ToastProvider({ children, ...options }: ToastProviderProps) {
  const { toasts, show, dismiss, pause, resume } = useToastQueue(options);
  const api = useMemo(() => ({ show, dismiss }), [show, dismiss]);
  return (
    <ToastContext.Provider value={api}>
      {children}
      <ToastRegion toasts={toasts} onDismiss={dismiss} onPause={pause} onResume={resume} />
    </ToastContext.Provider>
  );
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useToast(): ToastApi {
  const api = useContext(ToastContext);
  if (!api) throw new Error('useToast must be used inside <ToastProvider>');
  return api;
}

export interface ToastRegionProps {
  toasts: readonly Toast[];
  onDismiss: (id: number) => void;
  /** Called when the pointer enters or focus moves into a toast. */
  onPause?: (id: number) => void;
  /** Called when the pointer leaves or focus moves out of a toast. */
  onResume?: (id: number) => void;
}

const leavesToast = (event: FocusEvent<HTMLElement>) =>
  !event.currentTarget.contains(event.relatedTarget as Node | null);

export function ToastRegion({ toasts, onDismiss, onPause, onResume }: ToastRegionProps) {
  return (
    <div className="ui-toasts" role="region" aria-label="Notifications" aria-live="polite">
      {toasts.map((toast) => (
        <div
          key={toast.id}
          className={`ui-toast ui-toast--${toast.tone}`}
          role={toast.tone === 'danger' ? 'alert' : undefined}
          onMouseEnter={() => onPause?.(toast.id)}
          onMouseLeave={() => onResume?.(toast.id)}
          onFocus={(event) => leavesToast(event) && onPause?.(toast.id)}
          onBlur={(event) => leavesToast(event) && onResume?.(toast.id)}
        >
          <p className="ui-toast__text">{toast.message}</p>
          {toast.action ? (
            <button
              type="button"
              className="ui-toast__action"
              onClick={() => {
                toast.action?.onClick();
                onDismiss(toast.id);
              }}
            >
              {toast.action.label}
            </button>
          ) : (
            toast.durationMs === 0 && (
              // A toast that stays needs a way out; Figma's "OK" link (M · 2.6 Booking just changed).
              <button type="button" className="ui-toast__action" onClick={() => onDismiss(toast.id)}>
                OK
              </button>
            )
          )}
        </div>
      ))}
    </div>
  );
}
