import { ApiError } from '../api';

/** Human-readable text for anything thrown by `api()` (the server message is already user-facing). */
export function errorText(e: unknown): string {
  if (e instanceof ApiError) return e.message;
  if (e instanceof Error) return e.message;
  return 'Something went wrong. Please try again.';
}
