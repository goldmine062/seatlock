export interface SeatEvent {
  id: number;
  name: string;
  venue: string;
  startsAt: string;
  availableCount: number;
  heldCount: number;
  bookedCount: number;
  revenuePaise: number;
}

export type SeatStatus = 'AVAILABLE' | 'HELD' | 'BOOKED';

export interface Seat {
  id: number;
  rowLabel: string;
  seatNumber: number;
  tier: string;
  pricePaise: number;
  status: SeatStatus;
  holdId: string | null;
  holdExpiresAt: string | null;
}

export type SeatPatch = Pick<Seat, 'id' | 'status' | 'holdId' | 'holdExpiresAt'>;

export interface SeatUpdate {
  eventId: number;
  reason: 'HELD' | 'RELEASED' | 'EXPIRED' | 'BOOKED' | 'CANCELLED';
  seats: SeatPatch[];
  timestamp: string;
}

export interface Hold {
  holdId: string;
  eventId: number;
  userId: string;
  seatIds: number[];
  totalPaise: number;
  expiresAt: string;
}

export interface CheckoutAttempt {
  holdId: string;
  userId: string;
  userEmail: string;
  key: string;
}

export interface Booking {
  bookingId: string;
  holdId: string;
  eventId: number;
  userId: string;
  userEmail: string;
  status: 'CONFIRMED' | 'CANCELLED';
  totalPaise: number;
  seats: { seatId: number; rowLabel: string; seatNumber: number; tier: string; pricePaise: number }[];
  createdAt: string;
}

export interface Simulation {
  seatId: number;
  totalRequests: number;
  succeeded: number;
  conflicts: number;
  rateLimited: number;
  winnerUserId: string | null;
  p50Ms: number;
  p95Ms: number;
  maxMs: number;
}

export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  timestamp?: string;
}

export class ApiError extends Error {
  constructor(readonly status: number, readonly problem: ProblemDetail, readonly retryAfter: number) {
    super(problem.detail || problem.title || `The API returned HTTP ${status}.`);
    this.name = 'ApiError';
  }
}

const baseUrl = (import.meta.env.VITE_API_URL ?? '').replace(/\/+$/, '');

async function request<T>(path: string, options?: RequestInit): Promise<{ status: number; data: T }> {
  const response = await fetch(`${baseUrl}/api${path}`, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => ({})) as ProblemDetail;
    throw new ApiError(response.status, problem, Number(response.headers.get('Retry-After')) || 0);
  }
  const data = response.status === 204 ? undefined : await response.json();
  return { status: response.status, data: data as T };
}

function post<T>(path: string, body: object, headers?: Record<string, string>) {
  return request<T>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...headers },
    body: JSON.stringify(body),
  });
}

export const api = {
  events: (signal: AbortSignal) => request<SeatEvent[]>('/events', { signal }),
  seats: (eventId: number, signal: AbortSignal) => request<Seat[]>(`/events/${eventId}/seats`, { signal }),
  stream: (eventId: number) => new EventSource(`${baseUrl}/api/events/${eventId}/stream`),
  hold: (eventId: number, userId: string, seatIds: number[]) =>
    post<Hold>(`/events/${eventId}/holds`, { userId, seatIds }),
  release: (holdId: string, userId: string) =>
    request<void>(`/holds/${holdId}`, { method: 'DELETE', headers: { 'X-User-Id': userId } }),
  book: ({ key, ...body }: CheckoutAttempt) => post<Booking>('/bookings', body, { 'Idempotency-Key': key }),
  simulate: (eventId: number, seatId: number, concurrency: number) =>
    post<Simulation>(`/events/${eventId}/simulate`, { seatId, concurrency }),
};

export function errorMessage(error: unknown) {
  if (error instanceof ApiError) {
    return error.message;
  }
  return 'SeatLock could not reach the API. Try again.';
}
