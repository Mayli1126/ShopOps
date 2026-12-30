import { describe, expect, it } from 'vitest';
import { routeSpecs } from '@/app/routeConfig';
import {
  canAccess,
  canDecideApproval,
  canManageStoreMembers,
  canWriteStoreBusiness,
  getApprovalActionPermissions,
  type AccessContext,
} from './access';

const storeAdminContext: AccessContext = {
  authenticated: true,
  platformRole: 'NONE',
  stores: [{ storeId: 'store-1', name: '演示店铺', role: 'STORE_ADMIN' }],
  selectedStoreId: 'store-1',
};

const platformAdminContext: AccessContext = {
  authenticated: true,
  platformRole: 'PLATFORM_ADMIN',
  stores: [],
  selectedStoreId: null,
};

const noStoreContext: AccessContext = {
  authenticated: true,
  platformRole: 'NONE',
  stores: [],
  selectedStoreId: null,
};

describe('D16 store owner permissions', () => {
  it('allows STORE_ADMIN to access every store ops route except platform-only eval', () => {
    const opsRoutes = routeSpecs.filter((spec) => spec.group === 'ops');
    for (const spec of opsRoutes) {
      const allowed = canAccess(spec.access, storeAdminContext);
      if (spec.path === '/ops/eval') {
        expect(allowed, spec.path).toBe(false);
      } else {
        expect(allowed, spec.path).toBe(true);
      }
    }
  });

  it('keeps platform admin away from store ops pages and approvals', () => {
    expect(canAccess({ kind: 'platform' }, platformAdminContext)).toBe(true);
    for (const path of ['/ops', '/ops/products', '/ops/approvals', '/ops/support', '/ops/stores', '/ops/members']) {
      const spec = routeSpecs.find((item) => item.path === path);
      expect(spec, path).toBeDefined();
      expect(canAccess(spec!.access, platformAdminContext), path).toBe(false);
    }
    const traces = routeSpecs.find((item) => item.path === '/ops/traces');
    expect(canAccess(traces!.access, platformAdminContext)).toBe(true);
  });

  it('allows STORE_ADMIN or APPROVER to approve only when not the requester', () => {
    expect(
      canDecideApproval({
        mode: 'APPROVAL',
        storeRole: 'STORE_ADMIN',
        platformRole: 'NONE',
        requesterUserId: 'requester-1',
        currentUserId: 'owner-1',
      }),
    ).toBe(true);
    expect(
      canDecideApproval({
        mode: 'APPROVAL',
        storeRole: 'STORE_ADMIN',
        platformRole: 'NONE',
        requesterUserId: 'same-user',
        currentUserId: 'same-user',
      }),
    ).toBe(false);
    expect(
      canDecideApproval({
        mode: 'APPROVAL',
        storeRole: 'APPROVER',
        platformRole: 'NONE',
        requesterUserId: 'requester-1',
        currentUserId: 'approver-1',
      }),
    ).toBe(true);
    expect(
      canDecideApproval({
        mode: 'APPROVAL',
        storeRole: 'APPROVER',
        platformRole: 'NONE',
        requesterUserId: 'same-user',
        currentUserId: 'same-user',
      }),
    ).toBe(false);
    expect(
      canDecideApproval({
        mode: 'APPROVAL',
        storeRole: 'OPS',
        platformRole: 'NONE',
        requesterUserId: 'requester-1',
        currentUserId: 'ops-1',
      }),
    ).toBe(false);
  });

  it('never allows platform admin business approval even with a store role', () => {
    expect(
      canDecideApproval({
        mode: 'APPROVAL',
        storeRole: 'STORE_ADMIN',
        platformRole: 'PLATFORM_ADMIN',
        requesterUserId: 'requester-1',
        currentUserId: 'admin-1',
      }),
    ).toBe(false);
    expect(
      canDecideApproval({
        mode: 'CONFIRMATION',
        storeRole: 'STORE_ADMIN',
        platformRole: 'PLATFORM_ADMIN',
        requesterUserId: 'requester-1',
        currentUserId: 'admin-1',
      }),
    ).toBe(false);
  });

  it('D21 allows any active store member to confirm CONFIRMATION including the requester', () => {
    for (const role of ['STORE_ADMIN', 'OPS', 'CS', 'APPROVER'] as const) {
      expect(canDecideApproval({ mode: 'CONFIRMATION', storeRole: role })).toBe(true);
      expect(
        canDecideApproval({
          mode: 'CONFIRMATION',
          storeRole: role,
          requesterUserId: 'agent-user',
          currentUserId: 'member-1',
        }),
      ).toBe(true);
    }
    expect(
      canDecideApproval({
        mode: 'CONFIRMATION',
        storeRole: 'OPS',
        requesterUserId: 'ops-1',
        currentUserId: 'ops-1',
      }),
    ).toBe(true);
    expect(
      canDecideApproval({
        mode: 'CONFIRMATION',
        storeRole: null,
        requesterUserId: 'agent-user',
        currentUserId: 'member-1',
      }),
    ).toBe(false);
  });

  it('builds the D21 approval button matrix for PENDING and APPROVED states', () => {
    expect(
      getApprovalActionPermissions({
        mode: 'APPROVAL',
        status: 'PENDING',
        storeRole: 'STORE_ADMIN',
        requesterUserId: 'requester-1',
        currentUserId: 'owner-1',
      }),
    ).toMatchObject({
      canDecide: true,
      canReject: true,
      canRequestRevision: true,
      canCancel: false,
      isSelfApprovalBlocked: false,
    });
    expect(
      getApprovalActionPermissions({
        mode: 'APPROVAL',
        status: 'PENDING',
        storeRole: 'STORE_ADMIN',
        requesterUserId: 'same-user',
        currentUserId: 'same-user',
      }),
    ).toMatchObject({
      canDecide: true,
      canReject: true,
      canRequestRevision: true,
      canCancel: true,
      isSelfApprovalBlocked: false,
    });
    expect(
      getApprovalActionPermissions({
        mode: 'APPROVAL',
        status: 'PENDING',
        storeRole: 'APPROVER',
        requesterUserId: 'same-user',
        currentUserId: 'same-user',
      }),
    ).toMatchObject({
      canDecide: false,
      canReject: false,
      canRequestRevision: false,
      canCancel: true,
      isSelfApprovalBlocked: true,
    });
    expect(
      getApprovalActionPermissions({
        mode: 'APPROVAL',
        status: 'PENDING',
        storeRole: 'OPS',
        requesterUserId: 'requester-1',
        currentUserId: 'ops-1',
      }),
    ).toMatchObject({ canDecide: false, canCancel: false });
    expect(
      getApprovalActionPermissions({
        mode: 'CONFIRMATION',
        status: 'PENDING',
        storeRole: 'CS',
        requesterUserId: 'requester-1',
        currentUserId: 'cs-1',
      }),
    ).toMatchObject({ canDecide: true, canReject: true, canRequestRevision: true, canCancel: false });
    expect(
      getApprovalActionPermissions({
        mode: 'CONFIRMATION',
        status: 'PENDING',
        storeRole: 'OPS',
        requesterUserId: 'ops-1',
        currentUserId: 'ops-1',
      }),
    ).toMatchObject({ canDecide: true, canCancel: true });
    expect(
      getApprovalActionPermissions({
        mode: 'APPROVAL',
        status: 'APPROVED',
        storeRole: 'STORE_ADMIN',
        requesterUserId: 'requester-1',
        currentUserId: 'requester-1',
      }),
    ).toMatchObject({ canDecide: false, canCancel: true });
    expect(
      getApprovalActionPermissions({
        mode: 'APPROVAL',
        status: 'APPROVED',
        storeRole: 'APPROVER',
        requesterUserId: 'requester-1',
        currentUserId: 'approver-1',
      }),
    ).toMatchObject({ canDecide: false, canCancel: false });
    expect(
      getApprovalActionPermissions({
        mode: 'APPROVAL',
        status: 'EXECUTED',
        storeRole: 'STORE_ADMIN',
        requesterUserId: 'requester-1',
        currentUserId: 'requester-1',
      }),
    ).toMatchObject({ canDecide: false, canCancel: false });
  });

  it('restricts member management and store business writes to STORE_ADMIN when no job role is allowed', () => {
    expect(canManageStoreMembers('STORE_ADMIN', 'NONE')).toBe(true);
    expect(canManageStoreMembers('OPS', 'NONE')).toBe(false);
    expect(canManageStoreMembers('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
    expect(canWriteStoreBusiness('STORE_ADMIN', 'NONE')).toBe(true);
    expect(canWriteStoreBusiness('OPS', 'NONE')).toBe(false);
    expect(canWriteStoreBusiness('OPS', 'NONE', ['OPS'])).toBe(true);
    expect(canWriteStoreBusiness('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
  });
});

describe('D18 authenticated non-platform access', () => {
  it('allows a logged-in user without stores to access overview and store management only', () => {
    const ops = routeSpecs.find((spec) => spec.path === '/ops');
    const stores = routeSpecs.find((spec) => spec.path === '/ops/stores');
    const members = routeSpecs.find((spec) => spec.path === '/ops/members');
    const products = routeSpecs.find((spec) => spec.path === '/ops/products');
    expect(canAccess(ops!.access, noStoreContext)).toBe(true);
    expect(canAccess(stores!.access, noStoreContext)).toBe(true);
    expect(canAccess(members!.access, noStoreContext)).toBe(false);
    expect(canAccess(products!.access, noStoreContext)).toBe(false);
  });

  it('denies unauthenticated users and platform admins on non-platform routes', () => {
    const access = { kind: 'authenticatedNonPlatform' as const };
    expect(canAccess(access, { ...noStoreContext, authenticated: false })).toBe(false);
    expect(canAccess(access, platformAdminContext)).toBe(false);
  });
});
