import { canAccess, type AccessContext } from '@/auth/access';
import type { RouteSpec } from '@/app/routeConfig';
import { OPS_ROUTE_SPECS } from '@/app/routeConfig';

export interface MenuItemModel {
  key: string;
  label: string;
  children?: MenuItemModel[];
}

export function buildOpsMenuItems(context: AccessContext): MenuItemModel[] {
  const groups = new Map<string, MenuItemModel[]>();
  for (const spec of OPS_ROUTE_SPECS) {
    if (!spec.nav || !spec.navGroup) continue;
    if (!canAccess(spec.access, context)) continue;
    const group = spec.navGroup;
    if (!groups.has(group)) groups.set(group, []);
    groups.get(group)?.push({ key: spec.path, label: spec.title });
  }
  return Array.from(groups.entries()).map(([group, children]) => ({
    key: `group:${group}`,
    label: group,
    children,
  }));
}

export function visibleRouteSpecs(specs: RouteSpec[], context: AccessContext): RouteSpec[] {
  return specs.filter((spec) => canAccess(spec.access, context));
}

export function accessContextFromAuth(state: {
  status: string;
  user: { platform_role?: string } | null;
  stores: Array<{ storeId: string; name: string; role: 'STORE_ADMIN' | 'OPS' | 'CS' | 'APPROVER' }>;
  selectedStoreId: string | null;
}): AccessContext {
  return {
    authenticated: state.status === 'authenticated',
    platformRole: state.user?.platform_role ?? null,
    stores: state.stores,
    selectedStoreId: state.selectedStoreId,
  };
}
