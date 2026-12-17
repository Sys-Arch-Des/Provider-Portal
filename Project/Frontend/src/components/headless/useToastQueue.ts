// Headless toast queue (FE-U01): ids, auto-dismiss timers and a cap on how many show at once.
// Ships no markup; components/common/Toast renders the queue and gives pages useToast().

import { useCallback, useEffect, useRef, useState } from 'react';

export type ToastTone = 'info' | 'ok' | 'danger';

export interface ToastAction {
  label: string;
  onClick: () => void;
}

export interface ToastInput {
  message: string;
  tone?: ToastTone;
  /** Milliseconds before it closes by itself; 0 keeps it until dismissed. */
  durationMs?: number;
  /** One optional button, for example "Undo". Clicking it also closes the toast. */
  action?: ToastAction;
}

export interface Toast {
  id: number;
  message: string;
  tone: ToastTone;
  durationMs: number;
  action?: ToastAction;
}

export interface UseToastQueueOptions {
  /** How many toasts show at once; a new one pushes out the oldest. */
  max?: number;
  defaultDurationMs?: number;
}

export function useToastQueue({ max = 3, defaultDurationMs = 5000 }: UseToastQueueOptions = {}) {
  const [toasts, setToasts] = useState<Toast[]>([]);
  const nextId = useRef(1);
  const timers = useRef(new Map<number, ReturnType<typeof setTimeout>>());

  const clearTimer = useCallback((id: number) => {
    clearTimeout(timers.current.get(id));
    timers.current.delete(id);
  }, []);

  const dismiss = useCallback(
    (id: number) => {
      clearTimer(id);
      setToasts((list) => list.filter((t) => t.id !== id));
    },
    [clearTimer],
  );

  const show = useCallback(
    (input: ToastInput) => {
      const toast: Toast = {
        id: nextId.current++,
        message: input.message,
        tone: input.tone ?? 'info',
        durationMs: input.durationMs ?? defaultDurationMs,
        action: input.action,
      };
      if (toast.durationMs > 0) {
        timers.current.set(toast.id, setTimeout(() => dismiss(toast.id), toast.durationMs));
      }
      setToasts((list) => {
        const next = [...list, toast];
        next.slice(0, Math.max(0, next.length - max)).forEach((old) => clearTimer(old.id));
        return next.slice(-max);
      });
      return toast.id;
    },
    [clearTimer, defaultDurationMs, dismiss, max],
  );

  useEffect(() => {
    const all = timers.current;
    return () => {
      all.forEach((timer) => clearTimeout(timer));
      all.clear();
    };
  }, []);

  return { toasts, show, dismiss };
}
