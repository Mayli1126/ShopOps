import { create } from 'zustand';
import { authApi, type RegisterRequest } from '@/api/auth';
import { refreshAccessToken } from '@/api/client';
import type { AuthTokens, MeResult } from '@/api/types';
import type { StoreMembership, StoreRole } from '@/types';
import { getRefreshTokenStorage } from './refreshStorage';
import { clearRequestStoreId, setRequestStoreId } from './storeContext';
import { clearAccessToken, setAccessToken } from './tokenMemory';

const STORAGE_SELECTED_STORE_KEY = 'shopops:selectedStoreId';

export type AuthStatus = 'unknown' | 'anonymous' | 'authenticated';

export interface AuthUser {
  id: string;
  username: string;
  nickname?: string;
  platform_role?: string;
}

export interface AuthState {
  status: AuthStatus;
  user: AuthUser | null;
  stores: StoreMembership[];
  selectedStoreId: string | null;
  storeEpoch: number;
  login: (username: string, password: string) => Promise<void>;
  register: (input: RegisterRequest) => Promise<MeResult>;
  logout: () => Promise<void>;
  bootstrap: () => Promise<void>;
  selectStore: (storeId: string) => void;
  clearSession: () => void;
}

function readStoredStoreId(): string | null {
  try {
    return typeof window !== 'undefined' ? window.localStorage.getItem(STORAGE_SELECTED_STORE_KEY) : null;
  } catch {
    return null;
  }
}

function writeStoredStoreId(storeId: string | null): void {
  try {
    if (typeof window === 'undefined') return;
    if (storeId) window.localStorage.setItem(STORAGE_SELECTED_STORE_KEY, storeId);
    else window.localStorage.removeItem(STORAGE_SELECTED_STORE_KEY);
  } catch {
    // Storage is optional; never block auth on privacy-mode failures.
  }
}

function mapStores(me: MeResult): StoreMembership[] {
  const stores = me.stores ?? [];
  return stores
    .filter((store): store is { store_id: string; name?: string; role?: string } =>
      typeof store.store_id === 'string' && store.store_id.length > 0,
    )
    .map((store) => ({
      storeId: store.store_id,
      name: store.name ?? store.store_id,
      role: (store.role ?? 'OPS') as StoreRole,
    }));
}

function pickSelectedStore(
  stores: StoreMembership[],
  preferred: string | null,
  current: string | null,
): string | null {
  if (current && stores.some((store) => store.storeId === current)) return current;
  if (preferred && stores.some((store) => store.storeId === preferred)) return preferred;
  return stores[0]?.storeId ?? null;
}

async function saveTokens(tokens: AuthTokens): Promise<void> {
  setAccessToken(tokens.access_token);
  await getRefreshTokenStorage().save(tokens.refresh_token);
}

export const useAuthStore = create<AuthState>()((set, get) => ({
  status: 'unknown',
  user: null,
  stores: [],
  selectedStoreId: null,
  storeEpoch: 0,

  async login(username: string, password: string): Promise<void> {
    const tokens = await authApi.login({ username, password });
    await saveTokens(tokens);
    try {
      const me = await authApi.me();
      const stores = mapStores(me);
      const selected = pickSelectedStore(stores, readStoredStoreId(), null);
      setRequestStoreId(selected);
      writeStoredStoreId(selected);
      set({
        status: 'authenticated',
        user: me.user,
        stores,
        selectedStoreId: selected,
        storeEpoch: get().storeEpoch + 1,
      });
    } catch (error) {
      clearAccessToken();
      await getRefreshTokenStorage().clear();
      setRequestStoreId(null);
      writeStoredStoreId(null);
      throw error;
    }
  },

  async register(input: RegisterRequest): Promise<MeResult> {
    return authApi.register(input);
  },

  async logout(): Promise<void> {
    try {
      if (get().status === 'authenticated') {
        await authApi.logout();
      }
    } catch {
      // Local logout must always succeed even if the revoke call is unavailable.
    } finally {
      get().clearSession();
    }
  },

  async bootstrap(): Promise<void> {
    if (get().status !== 'unknown') return;
    const storage = getRefreshTokenStorage();
    if (storage.mode === 'memory') {
      const token = await storage.load();
      if (!token) {
        set({ status: 'anonymous' });
        return;
      }
    }
    const access = await refreshAccessToken();
    if (!access) {
      set({ status: 'anonymous' });
      clearRequestStoreId();
      return;
    }
    try {
      const me = await authApi.me();
      const stores = mapStores(me);
      const selected = pickSelectedStore(stores, readStoredStoreId(), null);
      setRequestStoreId(selected);
      writeStoredStoreId(selected);
      set({
        status: 'authenticated',
        user: me.user,
        stores,
        selectedStoreId: selected,
      });
    } catch {
      get().clearSession();
      set({ status: 'anonymous' });
    }
  },

  selectStore(storeId: string): void {
    const state = get();
    if (!state.stores.some((store) => store.storeId === storeId)) return;
    if (state.selectedStoreId === storeId) return;
    setRequestStoreId(storeId);
    writeStoredStoreId(storeId);
    set({
      selectedStoreId: storeId,
      storeEpoch: state.storeEpoch + 1,
    });
  },

  clearSession(): void {
    clearAccessToken();
    clearRequestStoreId();
    writeStoredStoreId(null);
    void getRefreshTokenStorage().clear();
    set({
      status: 'anonymous',
      user: null,
      stores: [],
      selectedStoreId: null,
      storeEpoch: get().storeEpoch + 1,
    });
  },
}));

export function resetAuthStoreForTests(): void {
  clearAccessToken();
  clearRequestStoreId();
  writeStoredStoreId(null);
  useAuthStore.setState({
    status: 'unknown',
    user: null,
    stores: [],
    selectedStoreId: null,
    storeEpoch: 0,
  });
}
