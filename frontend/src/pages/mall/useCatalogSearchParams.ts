import { useCallback, useMemo } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  buildCatalogUrlSearchParams,
  parseCatalogUrlState,
  type CatalogUrlState,
} from './catalogUtils';

interface AllowedFilters {
  keyword?: boolean;
  category?: boolean;
  store?: boolean;
}

export interface CatalogSearchParamsController {
  state: CatalogUrlState;
  update: (
    patch: Partial<CatalogUrlState>,
    options?: { resetPage?: boolean; replace?: boolean },
  ) => void;
  reset: () => void;
}

/**
 * URL query is the single source of truth for catalog filters, paging and sort.
 * Filtering/sorting changes reset page to 1 unless an explicit page patch is provided.
 */
export function useCatalogSearchParams(allowed: AllowedFilters): CatalogSearchParamsController {
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const allowedKey = `${Boolean(allowed.keyword)}:${Boolean(allowed.category)}:${Boolean(allowed.store)}`;

  const state = useMemo(
    () => parseCatalogUrlState(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const update = useCallback(
    (
      patch: Partial<CatalogUrlState>,
      options: { resetPage?: boolean; replace?: boolean } = {},
    ) => {
      const current = parseCatalogUrlState(new URLSearchParams(searchKey));
      const next: CatalogUrlState = { ...current, ...patch };
      if (options.resetPage !== false && patch.page === undefined) {
        next.page = 1;
      }
      const nextSearch = buildCatalogUrlSearchParams(next, allowed).toString();
      setSearchParams(new URLSearchParams(nextSearch), { replace: options.replace ?? false });
    },
    // allowedKey represents the stable filter allowlist; allowed object itself is recreated by callers.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [allowedKey, searchKey, setSearchParams],
  );

  const reset = useCallback(() => {
    setSearchParams(new URLSearchParams(), { replace: false });
  }, [setSearchParams]);

  return { state, update, reset };
}
