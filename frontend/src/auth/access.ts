import type { RouteAccess, StoreMembership, StoreRole } from '@/types';

export interface AccessContext {
  authenticated: boolean;
  platformRole?: string | null;
  stores: StoreMembership[];
  selectedStoreId: string | null;
}

export function isPlatformAdmin(platformRole?: string | null): boolean {
  return platformRole === 'PLATFORM_ADMIN';
}

export function selectedStoreRole(
  stores: StoreMembership[],
  selectedStoreId: string | null,
): StoreRole | null {
  if (!selectedStoreId) return null;
  return stores.find((store) => store.storeId === selectedStoreId)?.role ?? null;
}

export function canAccess(access: RouteAccess, context: AccessContext): boolean {
  switch (access.kind) {
    case 'public':
      return true;
    case 'authenticated':
      return context.authenticated;
    case 'authenticatedNonPlatform':
      return context.authenticated && !isPlatformAdmin(context.platformRole);
    case 'platform':
      return context.authenticated && isPlatformAdmin(context.platformRole);
    case 'store': {
      if (!context.authenticated) return false;
      const role = selectedStoreRole(context.stores, context.selectedStoreId);
      if (!role) return false;
      return !access.roles || access.roles.includes(role);
    }
    case 'storeOrPlatform': {
      if (!context.authenticated) return false;
      if (isPlatformAdmin(context.platformRole)) return true;
      const role = selectedStoreRole(context.stores, context.selectedStoreId);
      if (!role) return false;
      return !access.storeRoles || access.storeRoles.includes(role);
    }
    default:
      return false;
  }
}

export type ApprovalMode = 'APPROVAL' | 'CONFIRMATION';

export interface ApprovalDecisionInput {
  mode: ApprovalMode;
  storeRole: StoreRole | null;
  platformRole?: string | null;
  requesterUserId?: string | null;
  currentUserId?: string | null;
  /** Action-specific roles for non-STORE_ADMIN job roles on CONFIRMATION. */
  allowedRoles?: StoreRole[];
}

/**
 * D16: STORE_ADMIN owns all store permissions (including APPROVAL and
 * CONFIRMATION) except self-approval of an APPROVAL. Platform admins never
 * get business approval actions. Backend remains the final authority.
 */
export function canDecideApproval(input: ApprovalDecisionInput): boolean {
  if (isPlatformAdmin(input.platformRole)) return false;
  if (!input.storeRole) return false;

  const isSelf =
    Boolean(input.requesterUserId) &&
    Boolean(input.currentUserId) &&
    input.requesterUserId === input.currentUserId;

  if (input.mode === 'APPROVAL') {
    if (isSelf) return false;
    return input.storeRole === 'STORE_ADMIN' || input.storeRole === 'APPROVER';
  }

  // CONFIRMATION: STORE_ADMIN can always confirm; job roles need action roles,
  // except the requester themselves may confirm their own confirmation request.
  if (input.storeRole === 'STORE_ADMIN') return true;
  if (isSelf) return true;
  return (input.allowedRoles ?? []).includes(input.storeRole);
}

export function canManageStoreMembers(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  if (isPlatformAdmin(platformRole)) return false;
  return storeRole === 'STORE_ADMIN';
}

export function canWriteStoreBusiness(
  storeRole: StoreRole | null,
  platformRole?: string | null,
  allowedRoles?: StoreRole[],
): boolean {
  if (isPlatformAdmin(platformRole)) return false;
  if (!storeRole) return false;
  if (storeRole === 'STORE_ADMIN') return true;
  return (allowedRoles ?? []).includes(storeRole);
}
