import { useCallback, useEffect, useState } from 'react';
import type { Seat, SeatEvent } from './api';
import { CheckoutDrawer } from './CheckoutDrawer';
import { SeatMap } from './SeatMap';
import { Simulator } from './Simulator';
import { eventTime, localUserId, money, seatStatus } from './format';
import { useCheckout } from './useCheckout';
import { useEvents, useInventory } from './useInventory';
import type { Connection } from './useInventory';

function useNow() {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, []);
  return now;
}

function Header({ connection }: { connection: Connection | 'offline' }) {
  const status = { live: 'Live updates', connecting: 'Connecting', reconnecting: 'Reconnecting', offline: 'Offline' }[connection];
  return (
    <header className="site-header">
      <div className="shell flex items-center justify-between gap-4">
        <div className="brand flex items-center gap-3">
          <span className="brand-icon" aria-hidden="true"><span /></span>
          <span>SeatLock</span>
        </div>
        <div className={`connection connection-${connection}`} role="status">
          <span aria-hidden="true" />{status}
        </div>
      </div>
    </header>
  );
}

function EventStats({ event, seats, now }: { event: SeatEvent; seats: Seat[] | null; now: number }) {
  const totals = { AVAILABLE: 0, HELD: 0, BOOKED: 0 };
  for (const seat of seats ?? []) totals[seatStatus(seat, now)]++;
  const metrics = [
    { key: 'available', label: 'Available', value: seats ? totals.AVAILABLE : event.availableCount },
    { key: 'held', label: 'Held', value: seats ? totals.HELD : event.heldCount },
    { key: 'booked', label: 'Booked', value: seats ? totals.BOOKED : event.bookedCount },
    { key: 'revenue', label: 'Revenue', value: money(event.revenuePaise) },
  ];
  return (
    <dl className="event-stats" aria-label="Live event statistics">
      {metrics.map(({ key, label, value }) => (
        <div className="metric" key={key}>
          <dt><span className={`metric-dot metric-dot-${key}`} aria-hidden="true" />{label}</dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  );
}

export function App() {
  const [userId] = useState(localUserId);
  const now = useNow();
  const { events, error: eventsError, refresh: refreshEvents } = useEvents();
  const [eventChoice, setEventChoice] = useState<number | null>(null);
  const event = events?.find(({ id }) => id === eventChoice) ?? events?.[0];
  const eventId = event?.id ?? null;
  const inventory = useInventory(eventId, refreshEvents);
  const refreshSeats = inventory.refresh;
  const refresh = useCallback(() => { refreshSeats(); refreshEvents(); }, [refreshSeats, refreshEvents]);
  const checkout = useCheckout(eventId, userId, now, refresh);
  const [selection, setSelection] = useState<{ eventId: number | null; ids: number[] }>({ eventId: null, ids: [] });
  const selected = selection.eventId === eventId
    ? (inventory.seats ?? []).filter((seat) => selection.ids.includes(seat.id) && seatStatus(seat, now) === 'AVAILABLE')
    : [];
  const locked = Boolean(checkout.activeHold || checkout.action || (checkout.session.attempt && !checkout.session.booking));

  useEffect(() => {
    if (!inventory.seats) return;
    const available = new Set(inventory.seats.filter((seat) => seatStatus(seat, now) === 'AVAILABLE').map(({ id }) => id));
    setSelection((previous) => {
      if (previous.eventId !== eventId || previous.ids.length === 0) return previous;
      const ids = previous.ids.filter((id) => available.has(id));
      return ids.length === previous.ids.length ? previous : { eventId, ids };
    });
  }, [eventId, inventory.seats, now]);

  function toggle(seat: Seat) {
    if (locked || seatStatus(seat, now) !== 'AVAILABLE') return;
    const ids = selected.map(({ id }) => id);
    if (ids.includes(seat.id)) {
      setSelection({ eventId, ids: ids.filter((id) => id !== seat.id) });
    } else if (ids.length < 6) {
      if (checkout.session.booking) checkout.clearReceipt();
      setSelection({ eventId, ids: [...ids, seat.id] });
    }
  }

  async function holdSelected() {
    if (await checkout.reserve(selected.map(({ id }) => id))) setSelection({ eventId, ids: [] });
  }

  return (
    <>
      <Header connection={event ? inventory.connection : eventsError ? 'offline' : 'connecting'} />
      <main className="shell workspace">
        {event ? (
          <>
            <section className="event-overview" aria-labelledby="event-heading">
              <div className="event-top flex flex-wrap items-end justify-between gap-4">
                <div>
                  <h1 id="event-heading">{event.name}</h1>
                  <div className="event-meta flex flex-wrap items-center gap-x-3 gap-y-1">
                    <span>{event.venue}</span><span className="meta-divider" aria-hidden="true" />
                    <time dateTime={event.startsAt}>{eventTime(event.startsAt)}</time>
                  </div>
                </div>
                <div className="event-picker">
                  <label htmlFor="event-picker">Switch event</label>
                  <select id="event-picker" value={event.id} disabled={checkout.action !== null}
                    onChange={(change) => {
                      setEventChoice(Number(change.target.value));
                      setSelection({ eventId: null, ids: [] });
                    }}>
                    {events?.map((entry) => <option key={entry.id} value={entry.id}>{entry.name}</option>)}
                  </select>
                </div>
              </div>
              <EventStats event={event} seats={inventory.seats} now={now} />
              {eventsError && <p className="inline-error catalog-error" role="alert">
                {eventsError} <button type="button" className="text-button" onClick={refreshEvents}>Refresh event stats</button>
              </p>}
            </section>

            <div className="booking-layout">
              <SeatMap seats={inventory.seats} selectedIds={selected.map(({ id }) => id)} now={now}
                locked={locked} error={inventory.error} onToggle={toggle} onRefresh={refreshSeats} />
              <CheckoutDrawer key={event.id} seats={inventory.seats ?? []} selected={selected} checkout={checkout}
                onHold={() => { void holdSelected(); }} />
            </div>

            <Simulator key={event.id} eventId={event.id} seats={inventory.seats ?? []} now={now} onChanged={refresh} />
          </>
        ) : (
          <div className="catalog-empty" role={eventsError ? 'alert' : 'status'}>
            <h1>{eventsError ? 'Unable to load events' : events ? 'No events available' : 'Loading events…'}</h1>
            {eventsError && <><p>{eventsError}</p><button type="button" className="button button-primary" onClick={refreshEvents}>Try again</button></>}
          </div>
        )}
      </main>
    </>
  );
}
