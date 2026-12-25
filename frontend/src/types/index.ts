export type StoreRole = 'STORE_ADMIN' | 'OPS' | 'CS' | 'APPROVER';

export type PlatformRole = string | null;

export interface StoreMembership {
  storeId: string;
  name: string;
  role: StoreRole;
}

export type RouteAccess =
  | { kind: 'public' }
  | { kind: 'authenticated' }
  | { kind: 'authenticatedNonPlatform' }
  | { kind: 'store'; roles?: StoreRole[] }
  | { kind: 'platform' }
  | { kind: 'storeOrPlatform'; storeRoles?: StoreRole[] };

export type StateKind =
  | 'loading'
  | 'empty'
  | 'error'
  | 'forbidden'
  | 'not-found'
  | 'disabled'
  | 'out-of-stock'
  | 'sold-out-limit'
  | 'payment-pending'
  | 'approval-waiting'
  | 'executing'
  | 'execution-failed'
  | 'manual-takeover';
