import { useState } from 'react';
import { api, errorMessage } from './api';
import type { Seat, Simulation } from './api';
import { seatLabel, seatStatus, statusLabel } from './format';

const levels = [10, 25, 50] as const;

interface Props {
  eventId: number;
  seats: Seat[];
  now: number;
  onChanged: () => void;
}

export function Simulator({ eventId, seats, now, onChanged }: Props) {
  const [seatId, setSeatId] = useState<number | null>(null);
  const [level, setLevel] = useState(2);
  const [running, setRunning] = useState(false);
  const [result, setResult] = useState<Simulation | null>(null);
  const [error, setError] = useState('');
  const target = seats.find((seat) => seat.id === seatId)
    ?? seats.find((seat) => seatStatus(seat, now) === 'AVAILABLE') ?? seats[0];

  async function run() {
    if (!target || running) return;
    setSeatId(target.id);
    setRunning(true);
    setResult(null);
    setError('');
    try {
      const { data } = await api.simulate(eventId, target.id, levels[level]);
      setResult(data);
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setRunning(false);
      onChanged();
    }
  }

  return (
    <section className="sim-panel" aria-labelledby="sim-heading" aria-busy={running}>
      <div>
        <h2 id="sim-heading">Concurrency simulator</h2>
        <p className="sim-note">A successful simulation places a live hold on the seat.</p>
      </div>
      <form className="sim-controls" onSubmit={(event) => { event.preventDefault(); void run(); }}>
        <div className="sim-seat">
          <label htmlFor="simulation-seat">Seat</label>
          <select id="simulation-seat" disabled={running || !seats.length} value={target?.id ?? ''}
            onChange={(event) => setSeatId(Number(event.target.value))}>
            {!target && <option value="">No seats loaded</option>}
            {seats.map((seat) => (
              <option key={seat.id} value={seat.id}>{seatLabel(seat)} · {statusLabel(seatStatus(seat, now))}</option>
            ))}
          </select>
        </div>
        <div className="sim-concurrency">
          <label htmlFor="simulation-concurrency">Concurrent requests</label>
          <input id="simulation-concurrency" type="range" min={0} max={2} step={1} value={level}
            aria-valuetext={`${levels[level]} requests`} disabled={running}
            onChange={(event) => setLevel(Number(event.target.value))} />
          <div className="range-labels" aria-hidden="true">
            {levels.map((value, index) => <span key={value} className={index === level ? 'range-current' : ''}>{value}</span>)}
          </div>
        </div>
        <button type="submit" className="button button-dark" disabled={running || !target}>
          {running ? 'Running simulation…' : 'Run simulation'}
        </button>
      </form>
      {error && <p className="inline-error" role="alert">{error}</p>}
      {running && <p className="sr-only" role="status">Simulation running</p>}
      {result && (
        <dl className="sim-results" aria-label={`Results for ${result.totalRequests} requests`} aria-live="polite">
          <div className="result-success"><dt>Succeeded</dt><dd>{result.succeeded}</dd></div>
          <div><dt>Conflicts</dt><dd>{result.conflicts}</dd></div>
          <div><dt>Rate limited</dt><dd>{result.rateLimited}</dd></div>
          <div><dt>Winner</dt><dd className="result-winner">{result.winnerUserId ?? 'None'}</dd></div>
          <div><dt>p50 latency</dt><dd>{result.p50Ms}<small> ms</small></dd></div>
          <div><dt>p95 latency</dt><dd>{result.p95Ms}<small> ms</small></dd></div>
          <div><dt>Max latency</dt><dd>{result.maxMs}<small> ms</small></dd></div>
        </dl>
      )}
    </section>
  );
}
