import { useCallback, useEffect, useRef, useState } from 'react';
import {
  catalogApi,
  buildMallProductsQuery,
  isRequestAborted,
  type MallProductListQuery,
} from '@/api/catalog';
import type { MallProductDetail, PageData, MallProduct } from '@/api/types';

export interface AsyncResource<T> {
  data: T | null;
  loading: boolean;
  error: unknown;
  retry: () => void;
}

export function useMallProducts(query: MallProductListQuery | null): AsyncResource<PageData<MallProduct>> {
  const queryKey = query ? buildMallProductsQuery(query) : '';
  const queryRef = useRef(query);
  queryRef.current = query;
  const [reloadToken, setReloadToken] = useState(0);
  const [data, setData] = useState<PageData<MallProduct> | null>(null);
  const [loading, setLoading] = useState(Boolean(query));
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    if (!queryRef.current) {
      setData(null);
      setLoading(false);
      setError(null);
      return undefined;
    }
    const controller = new AbortController();
    setLoading(true);
    setError(null);
    setData(null);
    catalogApi
      .listProducts(queryRef.current, { signal: controller.signal })
      .then((page) => {
        if (controller.signal.aborted) return;
        setData(page);
        setLoading(false);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setError(caught);
        setLoading(false);
      });
    return () => controller.abort();
  }, [queryKey, reloadToken]);

  const retry = useCallback(() => setReloadToken((value) => value + 1), []);
  return { data, loading, error, retry };
}

export function useMallProductDetail(id: string | undefined): AsyncResource<MallProductDetail> {
  const [reloadToken, setReloadToken] = useState(0);
  const [data, setData] = useState<MallProductDetail | null>(null);
  const [loading, setLoading] = useState(Boolean(id));
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    if (!id) {
      setData(null);
      setLoading(false);
      setError(null);
      return undefined;
    }
    const controller = new AbortController();
    setLoading(true);
    setError(null);
    setData(null);
    catalogApi
      .getProduct(id, { signal: controller.signal })
      .then((detail) => {
        if (controller.signal.aborted) return;
        setData(detail);
        setLoading(false);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setError(caught);
        setLoading(false);
      });
    return () => controller.abort();
  }, [id, reloadToken]);

  const retry = useCallback(() => setReloadToken((value) => value + 1), []);
  return { data, loading, error, retry };
}
