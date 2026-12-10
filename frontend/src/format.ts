import type { Seat, SeatStatus } from './api';

const rupees = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 });
const date = new Intl.DateTimeFormat('en-IN', {
  weekday: 'short', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit', timeZoneName: 'short',
});

export function money(paise: number) {
  const fraction = paise % 100;
  return rupees.format(Math.trunc(paise / 100)) + (fraction ? `.${String(fraction).padStart(2, '0')}` : '');
}

export function eventTime(startsAt: string) {
  return date.format(Date.parse(startsAt));
}

export function seatLabel(seat: Pick<Seat, 'rowLabel' | 'seatNumber'>) {
  return `${seat.rowLabel}${seat.seatNumber}`;
}

export function statusLabel(status: SeatStatus) {
  return { AVAILABLE: 'Available', HELD: 'Held', BOOKED: 'Booked' }[status];
}

export function tierLabel(tier: string) {
  return tier === 'VIP' ? tier : tier.charAt(0) + tier.slice(1).toLowerCase();
}

export function secondsLeft(expiresAt: string, now: number) {
  return Math.max(0, Math.ceil((Date.parse(expiresAt) - now) / 1000));
}

export function seatStatus(seat: Seat, now: number): SeatStatus {
  return seat.status === 'HELD' && seat.holdExpiresAt && secondsLeft(seat.holdExpiresAt, now) === 0
    ? 'AVAILABLE' : seat.status;
}

export function countdown(seconds: number) {
  return [Math.floor(seconds / 60), seconds % 60].map((part) => String(part).padStart(2, '0')).join(':');
}

export function uuid() {
  if (typeof crypto.randomUUID === 'function') return crypto.randomUUID();
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

export function localUserId() {
  try {
    const key = 'seatlock.userId';
    const saved = localStorage.getItem(key);
    if (saved && saved.trim() && saved.length <= 100) return saved;
    const created = `user-${uuid()}`;
    localStorage.setItem(key, created);
    return created;
  } catch {
    return `user-${uuid()}`;
  }
}
