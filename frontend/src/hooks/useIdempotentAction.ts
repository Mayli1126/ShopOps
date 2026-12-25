import { useCallback, useEffect, useRef, useState } from 'react';
import { newIdempotencyKey } from '@/api/ids';

export interface IdempotentActionState<T> {
  run: () => Promise<T | undefined>;
  retry: () => Promise<T | undefined>;
  reset: () => void;
  pending: boolean;
  error: unknown;
  lastResult: T | undefined;
}

/**
 * One logical write operation owns one Idempotency-Key.
 * Double clicks are ignored while pending; retry reuses the same key.
 */
export function useIdempotentAction<T>(
  scopeKey: string,
  action: (idempotencyKey: string) => Promise<T>,
): IdempotentActionState<T> {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [lastResult, setLastResult] = useState<T | undefined>(undefined);
  const keyRef = useRef<string | null>(null);
  const pendingRef = useRef(false);
  const actionRef = useRef(action);
  actionRef.current = action;

  useEffect(() => {
    keyRef.current = null;
    pendingRef.current = false;
    setPending(false);
    setError(null);
    setLastResult(undefined);
  }, [scopeKey]);

  const execute = useCallback(async (): Promise<T | undefined> => {
    if (pendingRef.current) return undefined;
    if (!keyRef.current) keyRef.current = newIdempotencyKey();
    const key = keyRef.current;
    pendingRef.current = true;
    setPending(true);
    setError(null);
    try {
      const result = await actionRef.current(key);
      keyRef.current = null;
      setLastResult(result);
      return result;
    } catch (caught) {
      setError(caught);
      return undefined;
    } finally {
      pendingRef.current = false;
      setPending(false);
    }
  }, []);

  const reset = useCallback(() => {
    keyRef.current = null;
    pendingRef.current = false;
    setPending(false);
    setError(null);
    setLastResult(undefined);
  }, []);

  return { run: execute, retry: execute, reset, pending, error, lastResult };
}
