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
  /** Kept for callers from D16; D21 CONFIRMATION allows any active store role. */
  allowedRoles?: StoreRole[];
}

/**
 * D16/D21: APPROVAL requires STORE_ADMIN or APPROVER and never self-approval.
 * CONFIRMATION allows any active store member (including the requester).
 * Platform admins never get business approval actions. Backend remains final authority.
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

  // D21 CONFIRMATION: any active store member (STORE_ADMIN/OPS/CS/APPROVER),
  // including the requester, may confirm/reject/request revision.
  return true;
}

export interface ApprovalActionPermissionInput {
  mode: ApprovalMode;
  status: string;
  storeRole: StoreRole | null;
  platformRole?: string | null;
  requesterUserId?: string | null;
  currentUserId?: string | null;
}

export interface ApprovalActionPermissions {
  canDecide: boolean;
  canReject: boolean;
  canRequestRevision: boolean;
  canCancel: boolean;
  isSelfApprovalBlocked: boolean;
}

/**
 * D21 button matrix:
 * - PENDING APPROVAL: non-requester STORE_ADMIN/APPROVER may approve/reject/request-revision;
 *   requester gets self-approval warning and, when current user, cancel.
 * - PENDING CONFIRMATION: any active store member (including requester) may decide; requester may cancel.
 * - APPROVED: only the requester/current user may cancel.
 * - Terminal/other states: no actions.
 */
export function getApprovalActionPermissions(
  input: ApprovalActionPermissionInput,
): ApprovalActionPermissions {
  const none: ApprovalActionPermissions = {
    canDecide: false,
    canReject: false,
    canRequestRevision: false,
    canCancel: false,
    isSelfApprovalBlocked: false,
  };
  if (isPlatformAdmin(input.platformRole) || !input.storeRole) return none;

  const isSelf =
    Boolean(input.requesterUserId) &&
    Boolean(input.currentUserId) &&
    input.requesterUserId === input.currentUserId;

  if (input.status === 'PENDING') {
    if (input.mode === 'APPROVAL') {
      if (isSelf) {
        if (input.storeRole === 'STORE_ADMIN') {
          return {
            canDecide: true,
            canReject: true,
            canRequestRevision: true,
            canCancel: true,
            isSelfApprovalBlocked: false,
          };
        }
        return { ...none, canCancel: true, isSelfApprovalBlocked: true };
      }
      const canDecide = input.storeRole === 'STORE_ADMIN' || input.storeRole === 'APPROVER';
      return {
        canDecide,
        canReject: canDecide,
        canRequestRevision: canDecide,
        canCancel: false,
        isSelfApprovalBlocked: false,
      };
    }
    return {
      canDecide: true,
      canReject: true,
      canRequestRevision: true,
      canCancel: isSelf,
      isSelfApprovalBlocked: false,
    };
  }

  if (input.status === 'APPROVED') {
    return { ...none, canCancel: isSelf };
  }

  return none;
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
