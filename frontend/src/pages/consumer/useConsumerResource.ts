import { useCallback, useEffect, useRef, useState } from 'react';
import { isRequestAborted } from '@/api/catalog';

export interface ConsumerResource<T> {
  data: T | null;
  loading: boolean;
  error: unknown;
  retry: () => void;
}

/**
 * Generic keyed resource loader with abort-on-rerender and manual retry.
 * A null/empty key disables loading (used for pages without store context).
 */
export function useConsumerResource<T>(
  key: string,
  loader: (signal: AbortSignal) => Promise<T>,
): ConsumerResource<T> {
  const loaderRef = useRef(loader);
  loaderRef.current = loader;
  const [reloadToken, setReloadToken] = useState(0);
  const [data, setData] = useState<T | null>(null);
  const [loading, setLoading] = useState(Boolean(key));
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    if (!key) {
      setData(null);
      setLoading(false);
      setError(null);
      return undefined;
    }
    const controller = new AbortController();
    setLoading(true);
    setError(null);
    setData(null);
    loaderRef.current(controller.signal)
      .then((result) => {
        if (controller.signal.aborted) return;
        setData(result);
        setLoading(false);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setError(caught);
        setLoading(false);
      });
    return () => controller.abort();
  }, [key, reloadToken]);

  const retry = useCallback(() => setReloadToken((value) => value + 1), []);
  return { data, loading, error, retry };
}
