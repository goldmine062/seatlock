import { useState } from 'react';
import type { Seat } from './api';
import { countdown, money, seatLabel } from './format';
import type { CheckoutReport, useCheckout } from './useCheckout';

interface Props {
  seats: Seat[];
  selected: Seat[];
  checkout: ReturnType<typeof useCheckout>;
  onHold: () => void;
}

function Reports({ reports }: { reports: CheckoutReport[] }) {
  if (!reports.length) return null;
  return (
    <div className="checkout-reports" aria-live="polite">
      <h3>Duplicate checkout responses</h3>
      {reports.map((report, index) => (
        <details key={index}>
          <summary>
            <span>Request {index + 1}</span>
            <strong className={'booking' in report ? 'report-ok' : 'report-error'}>
              {report.status === null ? 'Network error' : `HTTP ${report.status}`}
            </strong>
          </summary>
          <pre>{JSON.stringify('booking' in report ? report.booking : report.problem, null, 2)}</pre>
        </details>
      ))}
      {reports.length === 2 && reports.every((report) => 'booking' in report)
        && 'booking' in reports[0] && 'booking' in reports[1]
        && reports[0].booking.bookingId === reports[1].booking.bookingId && (
        <p>Both responses returned the same booking.</p>
      )}
    </div>
  );
}

export function CheckoutDrawer({ seats, selected, checkout, onHold }: Props) {
  const { session, activeHold, remaining, action, error, retryIn } = checkout;
  const [email, setEmail] = useState(session.attempt?.userEmail ?? '');
  const busy = action !== null;
  const heldOrSelected = activeHold
    ? activeHold.seatIds.map((id) => seats.find((seat) => seat.id === id)).filter((seat) => seat !== undefined)
    : selected;
  const subtotal = activeHold?.totalPaise ?? selected.reduce((sum, seat) => sum + seat.pricePaise, 0);
  const resume = Boolean(session.attempt && !session.booking);
  const formEmail = session.attempt?.userEmail ?? email;

  return (
    <aside id="checkout" className={`checkout-drawer${activeHold || resume || session.booking ? '' : ' checkout-drawer-selection'}`}
      aria-labelledby="checkout-heading" aria-busy={busy}>
      <div className="drawer-title flex items-center justify-between gap-3">
        <h2 id="checkout-heading">Checkout</h2>
        {!session.booking && <span className="selection-cap" aria-label="Selected seats out of six">
          {activeHold?.seatIds.length ?? selected.length} / 6
        </span>}
      </div>

      {session.booking ? (
        <div className="receipt">
          <div className="receipt-state">
            <span aria-hidden="true">{session.booking.status === 'CONFIRMED' ? '✓' : '–'}</span>
            {session.booking.status === 'CONFIRMED' ? 'Booking confirmed' : 'Booking cancelled'}
          </div>
          <p className="receipt-seats">{session.booking.seats.map(seatLabel).join(', ')} <span>{money(session.booking.totalPaise)}</span></p>
          <div className="receipt-reference"><span>Booking reference</span><strong>{session.booking.bookingId}</strong></div>
          <button type="button" className="button button-secondary w-full" disabled={busy || !session.attempt}
            onClick={() => checkout.checkout(formEmail, true)}>
            {action === 'retry' ? 'Testing retry…' : 'Test duplicate checkout retry'}
          </button>
          <button type="button" className="text-button" disabled={busy} onClick={checkout.clearReceipt}>Select more seats</button>
        </div>
      ) : (
        <>
          {activeHold ? (
            <div className={`hold-timer${remaining <= 30 ? ' hold-timer-urgent' : ''}`}>
              <span><span className="timer-dot" aria-hidden="true" /> Hold expires in</span>
              <strong role="timer" aria-label={`Hold expires in ${remaining} seconds`}>{countdown(remaining)}</strong>
            </div>
          ) : session.hold && !resume ? (
            <p className="inline-notice" role="status">Your hold expired. Select seats to continue.</p>
          ) : null}

          {heldOrSelected.length ? (
            <ul className="selection-list" aria-label={activeHold ? 'Held seats' : 'Selected seats'}>
              {heldOrSelected.map((seat) => (
                <li key={seat.id}><span className="selected-seat-label">{seatLabel(seat)}</span><span>{money(seat.pricePaise)}</span></li>
              ))}
            </ul>
          ) : !resume && !activeHold ? (
            <div className="checkout-empty">
              <span className="empty-seat" aria-hidden="true" />
              <strong>No seats selected</strong>
              <p>Choose up to 6 seats on the map.</p>
            </div>
          ) : null}

          {!resume || activeHold ? (
            <div className="subtotal"><span>Subtotal</span><strong>{money(subtotal)}</strong></div>
          ) : null}

          {activeHold || resume ? (
            <form className="checkout-form" onSubmit={(event) => {
              event.preventDefault();
              checkout.checkout(formEmail, false);
            }}>
              {!activeHold && <p className="inline-notice">Retry the previous checkout to check its result.</p>}
              <label htmlFor="booking-email">Email address</label>
              <input id="booking-email" name="email" type="email" autoComplete="email" required maxLength={160}
                placeholder="you@example.com" value={formEmail} readOnly={Boolean(session.attempt)}
                onChange={(event) => setEmail(event.target.value)} />
              <button type="submit" className="button button-primary w-full" disabled={busy}>
                {action === 'checkout' ? 'Confirming…' : resume ? 'Retry checkout' : 'Confirm booking'}
              </button>
              <button type="button" className="button button-secondary w-full" disabled={busy}
                onClick={(event) => {
                  if (event.currentTarget.form?.reportValidity()) checkout.checkout(formEmail, true);
                }}>
                {action === 'retry' ? 'Testing retry…' : 'Test duplicate checkout retry'}
              </button>
              {activeHold && <button type="button" className="text-button" disabled={busy} onClick={checkout.release}>
                {action === 'release' ? 'Releasing…' : 'Release hold'}
              </button>}
            </form>
          ) : (
            <button type="button" className="button button-primary w-full" disabled={busy || !selected.length || retryIn > 0} onClick={onHold}>
              {action === 'hold' ? 'Holding seats…' : 'Hold selected seats'}
            </button>
          )}
        </>
      )}

      {error && <p className="inline-error" role="alert">{error}</p>}
      {retryIn > 0 && <p className="inline-notice" role="status">Hold requests can resume in {countdown(retryIn)}.</p>}
      <Reports reports={session.reports} />
    </aside>
  );
}
