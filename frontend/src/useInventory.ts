import { useCallback, useEffect, useRef, useState } from 'react';
import { api, errorMessage } from './api';
import type { Seat, SeatEvent, SeatPatch, SeatUpdate } from './api';

export function useEvents() {
  const [events, setEvents] = useState<SeatEvent[] | null>(null);
  const [error, setError] = useState('');
  const pending = useRef<AbortController | null>(null);

  const refresh = useCallback(() => {
    pending.current?.abort();
    const pendingRequest = new AbortController();
    pending.current = pendingRequest;
    void api.events(pendingRequest.signal).then(({ data }) => {
      if (pendingRequest.signal.aborted) return;
      setEvents(data);
      setError('');
    }).catch((failure: unknown) => {
      if (!pendingRequest.signal.aborted) setError(errorMessage(failure));
    });
  }, []);

  useEffect(() => {
    refresh();
    return () => pending.current?.abort();
  }, [refresh]);

  return { events, error, refresh };
}

export type Connection = 'connecting' | 'live' | 'reconnecting';

interface Inventory {
  eventId: number | null;
  seats: Seat[] | null;
  connection: Connection;
  error: string;
}

function emptyInventory(eventId: number | null): Inventory {
  return { eventId, seats: null, connection: 'connecting', error: '' };
}

function patchSeats(seats: Seat[], patches: Map<number, SeatPatch>) {
  return seats.map((seat) => {
    const patch = patches.get(seat.id);
    return patch ? { ...seat, ...patch } : seat;
  });
}

function sortableInstant(instant: string) {
  return instant.replace(/(?:\.(\d+))?Z$/, (_, fraction = '') => `.${fraction.padEnd(9, '0')}Z`);
}

export function useInventory(eventId: number | null, refreshEvents: () => void) {
  const [inventory, setInventory] = useState(() => emptyInventory(null));
  const refreshCurrent = useRef<(() => void) | null>(null);
  const refresh = useCallback(() => refreshCurrent.current?.(), []);

  useEffect(() => {
    if (eventId === null) return;

    let mounted = true;
    let pending: { controller: AbortController; patches: Map<number, SeatPatch> } | null = null;
    let statsTimer: number | undefined;
    const lastUpdate = new Map<number, string>();
    setInventory(emptyInventory(eventId));

    const loadSeats = () => {
      pending?.controller.abort();
      const job = { controller: new AbortController(), patches: new Map<number, SeatPatch>() };
      pending = job;
      void api.seats(eventId, job.controller.signal).then(({ data }) => {
        if (!mounted || job.controller.signal.aborted) return;
        pending = null;
        const seats = patchSeats(data, job.patches);
        setInventory((previous) => ({ ...previous, seats, error: '' }));
      }).catch((failure: unknown) => {
        if (!mounted || job.controller.signal.aborted) return;
        pending = null;
        setInventory((previous) => ({ ...previous, error: errorMessage(failure) }));
      });
    };

    refreshCurrent.current = loadSeats;
    loadSeats();
    const stream = api.stream(eventId);
    stream.onopen = () => {
      if (!mounted) return;
      setInventory((previous) => ({ ...previous, connection: 'live' }));
      loadSeats();
      refreshEvents();
    };
    stream.onerror = () => {
      if (mounted) setInventory((previous) => ({ ...previous, connection: 'reconnecting' }));
    };
    stream.addEventListener('seat_updated', (message: MessageEvent<string>) => {
      if (!mounted) return;
      let update: SeatUpdate;
      try {
        update = JSON.parse(message.data) as SeatUpdate;
        if (update.eventId !== eventId || typeof update.timestamp !== 'string' || !Array.isArray(update.seats)) return;
      } catch {
        return;
      }

      const timestamp = sortableInstant(update.timestamp);
      const patches = new Map<number, SeatPatch>();
      for (const seat of update.seats) {
        const previousTime = lastUpdate.get(seat.id);
        if (previousTime && timestamp < previousTime) continue;
        lastUpdate.set(seat.id, timestamp);
        patches.set(seat.id, seat);
        pending?.patches.set(seat.id, seat);
      }
      if (!patches.size) return;
      setInventory((previous) => previous.seats ? { ...previous, seats: patchSeats(previous.seats, patches) } : previous);
      window.clearTimeout(statsTimer);
      statsTimer = window.setTimeout(refreshEvents, 120);
    });

    return () => {
      mounted = false;
      stream.close();
      pending?.controller.abort();
      window.clearTimeout(statsTimer);
      refreshCurrent.current = null;
    };
  }, [eventId, refreshEvents]);

  return { ...(inventory.eventId === eventId ? inventory : emptyInventory(eventId)), refresh };
}
