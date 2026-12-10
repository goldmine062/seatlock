import type { CSSProperties } from 'react';
import type { Seat } from './api';
import { countdown, money, seatLabel, secondsLeft, seatStatus, statusLabel, tierLabel } from './format';

const legend = [
  ['available', 'Available'],
  ['held', 'Held'],
  ['booked', 'Booked'],
  ['selected', 'Selected'],
] as const;

interface Props {
  seats: Seat[] | null;
  selectedIds: number[];
  now: number;
  locked: boolean;
  error: string;
  onToggle: (seat: Seat) => void;
  onRefresh: () => void;
}

export function SeatMap({ seats, selectedIds, now, locked, error, onToggle, onRefresh }: Props) {
  const rows = new Map<string, Seat[]>();
  const tiers = new Map<string, number>();
  for (const seat of seats ?? []) {
    const row = rows.get(seat.rowLabel) ?? [];
    row.push(seat);
    rows.set(seat.rowLabel, row);
    tiers.set(seat.tier, Math.min(tiers.get(seat.tier) ?? seat.pricePaise, seat.pricePaise));
  }
  const columns = Math.max(1, ...Array.from(rows.values(), (row) => row.length));

  return (
    <section className="map-panel" aria-labelledby="seat-map-heading">
      <div className="map-heading flex flex-wrap items-center justify-between gap-x-6 gap-y-3">
        <h2 id="seat-map-heading">Seat map</h2>
        <ul className="map-legend flex flex-wrap items-center gap-x-4 gap-y-2" aria-label="Seat status legend">
          {legend.map(([state, label]) => (
            <li key={state}><span className={`swatch swatch-${state}`} aria-hidden="true" />{label}</li>
          ))}
        </ul>
      </div>

      {seats?.length ? (
        <div className="map-scroll">
          <div className="map-canvas" style={{ '--seat-columns': columns } as CSSProperties}>
            <div className="stage" aria-label="Stage at the front of the venue"><span>Stage</span></div>
            <div className="seat-rows">
              {Array.from(rows, ([label, row]) => (
                <div key={label} className="seat-row" role="group" aria-label={`Row ${label}, ${tierLabel(row[0].tier)}`}>
                  <div className="row-marker" aria-hidden="true">{label}</div>
                  {row.sort((a, b) => a.seatNumber - b.seatNumber).map((seat) => {
                    const status = seatStatus(seat, now);
                    const selected = selectedIds.includes(seat.id) && status === 'AVAILABLE';
                    const blocked = locked || status !== 'AVAILABLE' || (!selected && selectedIds.length >= 6);
                    const expiresIn = status === 'HELD' && seat.holdExpiresAt ? secondsLeft(seat.holdExpiresAt, now) : null;

                    return (
                      <div className="seat-unit" key={seat.id}>
                        <button type="button" className={`seat seat-${selected ? 'selected' : status.toLowerCase()}`}
                          aria-label={`Seat ${seatLabel(seat)}`} aria-describedby={`seat-tip-${seat.id}`}
                          aria-pressed={selected} aria-disabled={blocked} onClick={() => { if (!blocked) onToggle(seat); }}>
                          <span>{seat.seatNumber}</span>
                        </button>
                        <span className="seat-tip" id={`seat-tip-${seat.id}`} role="tooltip">
                          <strong>{seatLabel(seat)} · {tierLabel(seat.tier)}</strong>
                          <span>{money(seat.pricePaise)} · {statusLabel(status)}</span>
                          {expiresIn !== null && <span>Hold ends in {countdown(expiresIn)}</span>}
                        </span>
                      </div>
                    );
                  })}
                </div>
              ))}
            </div>
          </div>
        </div>
      ) : (
        <div className="map-empty" role={error ? 'alert' : 'status'}>
          <p>{error || (seats ? 'This event has no seats.' : 'Loading seats…')}</p>
          {error && <button type="button" className="map-retry" onClick={onRefresh}>Reload seat map</button>}
        </div>
      )}

      {tiers.size > 0 && (
        <ul className="map-prices flex flex-wrap items-center gap-x-6 gap-y-2" aria-label="Seat prices by tier">
          {Array.from(tiers, ([tier, price]) => (
            <li key={tier}><span>{tierLabel(tier)}</span><strong>{money(price)}</strong></li>
          ))}
        </ul>
      )}
      {error && seats?.length ? (
        <div className="map-refresh-error" role="alert">
          <span>{error}</span><button type="button" className="map-retry" onClick={onRefresh}>Refresh seats</button>
        </div>
      ) : null}
    </section>
  );
}
