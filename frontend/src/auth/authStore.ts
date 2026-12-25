import { create } from 'zustand';
import { authApi, type RegisterRequest } from '@/api/auth';
import { refreshSession } from '@/api/client';
import { isApiError } from '@/api/errors';
import type { MeResult } from '@/api/types';
import type { StoreMembership, StoreRole } from '@/types';
import { clearRequestStoreId, setRequestStoreId } from './storeContext';
import { clearAccessToken, setAccessToken } from './tokenMemory';

const STORAGE_SELECTED_STORE_KEY = 'shopops:selectedStoreId';
const VALID_STORE_ROLES: StoreRole[] = ['STORE_ADMIN', 'OPS', 'CS', 'APPROVER'];

export type AuthStatus = 'unknown' | 'anonymous' | 'authenticated' | 'error';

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
  bootstrapError: unknown;
  logoutWarning: string | null;
  login: (username: string, password: string) => Promise<void>;
  register: (input: RegisterRequest) => Promise<MeResult>;
  logout: () => Promise<void>;
  bootstrap: () => Promise<void>;
  refreshMe: () => Promise<MeResult>;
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

function isStoreRole(value: unknown): value is StoreRole {
  return typeof value === 'string' && (VALID_STORE_ROLES as string[]).includes(value);
}

/** Strictly validate backend roles; never default a missing/unknown role to OPS. */
function mapStores(me: MeResult): StoreMembership[] {
  const stores = me.stores ?? [];
  const mapped: StoreMembership[] = [];
  for (const store of stores) {
    if (
      !store ||
      typeof store.store_id !== 'string' ||
      !store.store_id ||
      typeof store.name !== 'string' ||
      !store.name ||
      !isStoreRole(store.role)
    ) {
      continue;
    }
    mapped.push({ storeId: store.store_id, name: store.name, role: store.role });
  }
  return mapped;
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

export const useAuthStore = create<AuthState>()((set, get) => ({
  status: 'unknown',
  user: null,
  stores: [],
  selectedStoreId: null,
  storeEpoch: 0,
  bootstrapError: null,
  logoutWarning: null,

  async login(username: string, password: string): Promise<void> {
    const tokens = await authApi.login({ username, password });
    setAccessToken(tokens.access_token);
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
        bootstrapError: null,
        logoutWarning: null,
      });
    } catch (error) {
      clearAccessToken();
      clearRequestStoreId();
      writeStoredStoreId(null);
      throw error;
    }
  },

  async register(input: RegisterRequest): Promise<MeResult> {
    return authApi.register(input);
  },

  async logout(): Promise<void> {
    let warning: string | null = null;
    try {
      if (get().status === 'authenticated') {
        await authApi.logout();
      }
    } catch {
      warning = '服务端会话可能尚未撤销，请稍后重试退出或关闭浏览器。';
    } finally {
      get().clearSession();
      if (warning) set({ logoutWarning: warning });
    }
  },

  async bootstrap(): Promise<void> {
    if (get().status === 'authenticated' || get().status === 'anonymous') return;
    set({ status: 'unknown', bootstrapError: null });
    const outcome = await refreshSession();
    if (outcome.status === 'unauthorized') {
      clearAccessToken();
      clearRequestStoreId();
      writeStoredStoreId(null);
      set({
        status: 'anonymous',
        user: null,
        stores: [],
        selectedStoreId: null,
        bootstrapError: null,
      });
      return;
    }
    if (outcome.status === 'error') {
      set({ status: 'error', bootstrapError: outcome.error });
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
        storeEpoch: get().storeEpoch + 1,
        bootstrapError: null,
        logoutWarning: null,
      });
    } catch (error) {
      if (isApiError(error) && error.httpStatus === 401) {
        get().clearSession();
        return;
      }
      clearAccessToken();
      set({ status: 'error', bootstrapError: error });
    }
  },

  async refreshMe(): Promise<MeResult> {
    const me = await authApi.me();
    const previous = get();
    const stores = mapStores(me);
    const selected = pickSelectedStore(stores, readStoredStoreId(), previous.selectedStoreId);
    const previousSelectedRole = previous.stores.find(
      (store) => store.storeId === previous.selectedStoreId,
    )?.role;
    const nextSelectedRole = stores.find((store) => store.storeId === selected)?.role;
    const shouldRemount = selected !== previous.selectedStoreId || previousSelectedRole !== nextSelectedRole;
    setRequestStoreId(selected);
    writeStoredStoreId(selected);
    set({
      status: 'authenticated',
      user: me.user,
      stores,
      selectedStoreId: selected,
      storeEpoch: shouldRemount ? previous.storeEpoch + 1 : previous.storeEpoch,
      bootstrapError: null,
    });
    return me;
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
    set({
      status: 'anonymous',
      user: null,
      stores: [],
      selectedStoreId: null,
      storeEpoch: get().storeEpoch + 1,
      bootstrapError: null,
      logoutWarning: null,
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
    bootstrapError: null,
    logoutWarning: null,
  });
}
