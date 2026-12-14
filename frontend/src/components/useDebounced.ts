import { useEffect, useState } from 'react';

/** Returns `value` after it has stopped changing for `delayMs` (used for search boxes). */
export function useDebounced<T>(value: T, delayMs = 350): T {
  const [v, setV] = useState(value);
  useEffect(() => {
    const t = setTimeout(() => setV(value), delayMs);
    return () => clearTimeout(t);
  }, [value, delayMs]);
  return v;
}
