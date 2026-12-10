import { useRef, useState } from 'react';
import { ApiError, api, errorMessage } from './api';
import type { Booking, CheckoutAttempt, Hold, ProblemDetail } from './api';
import { secondsLeft, uuid } from './format';

export type CheckoutReport =
  | { status: number; booking: Booking }
  | { status: number | null; problem: ProblemDetail };

interface Session {
  hold: Hold | null;
  attempt: CheckoutAttempt | null;
  booking: Booking | null;
  reports: CheckoutReport[];
}

type Sessions = Record<number, Session>;
type Action = 'hold' | 'release' | 'checkout' | 'retry';
const emptySession: Session = { hold: null, attempt: null, booking: null, reports: [] };

function loadSessions(key: string): Sessions {
  try {
    return JSON.parse(sessionStorage.getItem(key) ?? '{}') ?? {};
  } catch {
    return {};
  }
}

async function checkoutReport(attempt: CheckoutAttempt): Promise<CheckoutReport> {
  try {
    const { status, data } = await api.book(attempt);
    return { status, booking: data };
  } catch (failure) {
    return failure instanceof ApiError
      ? { status: failure.status, problem: { ...failure.problem, detail: failure.message } }
      : { status: null, problem: { detail: errorMessage(failure) } };
  }
}

export function useCheckout(eventId: number | null, userId: string, now: number, onChanged: () => void) {
  const storageKey = `seatlock.checkout:${userId}`;
  const [sessions, setSessions] = useState(() => loadSessions(storageKey));
  const savedSessions = useRef(sessions);
  const [action, setAction] = useState<Action | null>(null);
  const inFlight = useRef(false);
  const [notice, setNotice] = useState<{ eventId: number | null; message: string } | null>(null);
  const [retryUntil, setRetryUntil] = useState(0);
  const session = eventId === null ? emptySession : sessions[eventId] ?? emptySession;
  const remaining = session.hold ? secondsLeft(session.hold.expiresAt, now) : 0;
  const activeHold = remaining > 0 ? session.hold : null;

  function update(patch: Partial<Session>) {
    if (eventId === null) return;
    const next = {
      ...savedSessions.current,
      [eventId]: { ...(savedSessions.current[eventId] ?? emptySession), ...patch },
    };
    savedSessions.current = next;
    setSessions(next);
    try {
      sessionStorage.setItem(storageKey, JSON.stringify(next));
    } catch {
      // Checkout remains usable when browser storage is unavailable.
    }
  }

  async function perform(kind: Action, work: () => Promise<void>) {
    if (eventId === null || inFlight.current) return false;
    inFlight.current = true;
    setAction(kind);
    setNotice(null);
    try {
      await work();
      return true;
    } catch (failure) {
      if (failure instanceof ApiError && failure.status === 429 && failure.retryAfter > 0) {
        setRetryUntil(Date.now() + failure.retryAfter * 1000);
      }
      setNotice({ eventId, message: errorMessage(failure) });
      return false;
    } finally {
      inFlight.current = false;
      setAction(null);
      onChanged();
    }
  }

  function reserve(seatIds: number[]) {
    if (eventId === null || !seatIds.length || activeHold || Date.now() < retryUntil) {
      return Promise.resolve(false);
    }
    return perform('hold', async () => {
      const { data } = await api.hold(eventId, userId, seatIds);
      update({ ...emptySession, hold: data });
    });
  }

  function release() {
    const hold = session.hold;
    if (!hold) return;
    void perform('release', async () => {
      await api.release(hold.holdId, userId);
      update(emptySession);
    });
  }

  function checkout(email: string, duplicate: boolean) {
    void perform(duplicate ? 'retry' : 'checkout', async () => {
      let attempt = session.attempt;
      if (!attempt) {
        if (!activeHold || !email.trim()) return;
        attempt = { holdId: activeHold.holdId, userId, userEmail: email.trim(), key: uuid() };
        update({ attempt, reports: [] });
      }

      const first = await checkoutReport(attempt);
      const results = duplicate ? [first, await checkoutReport(attempt)] : [first];
      const successful = results.filter((result) => 'booking' in result).at(-1);
      if (successful && 'booking' in successful) {
        update({ hold: null, booking: successful.booking, reports: duplicate ? results : [] });
        return;
      }

      const failure = results.at(-1)!;
      if ('problem' in failure) {
        const type = failure.problem.type;
        const holdGone = type?.endsWith('/hold-expired') || failure.status === 404;
        const allowNewAttempt = holdGone || failure.status === 400 || type?.endsWith('/idempotency-conflict');
        update({
          hold: holdGone ? null : session.hold,
          attempt: allowNewAttempt ? null : attempt,
          reports: duplicate ? results : [],
        });
        if (!duplicate) setNotice({ eventId, message: failure.problem.detail || 'Checkout failed.' });
      }
    });
  }

  function clearReceipt() {
    update(emptySession);
    setNotice(null);
  }

  return {
    session, activeHold, remaining, action, reserve, release, checkout, clearReceipt,
    error: notice?.eventId === eventId ? notice.message : '',
    retryIn: Math.max(0, Math.ceil((retryUntil - now) / 1000)),
  };
}
