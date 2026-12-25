import { describe, expect, it } from 'vitest';
import { routeSpecs } from './routeConfig';

const REQUIRED_PATHS = [
  '/login',
  '/register',
  '/',
  '/category/:categoryId',
  '/search',
  '/products/:id',
  '/flash-sales',
  '/flash-sales/:activityId',
  '/coupons',
  '/cart',
  '/checkout',
  '/addresses',
  '/orders',
  '/orders/:id',
  '/my-coupons',
  '/notifications',
  '/support',
  '/support/:ticketId',
  '/ops',
  '/ops/products',
  '/ops/products/:id',
  '/ops/inventory',
  '/ops/inventory/alerts',
  '/ops/purchase-orders',
  '/ops/orders',
  '/ops/orders/:id',
  '/ops/refunds',
  '/ops/refunds/:id',
  '/ops/ads',
  '/ops/ads/imports',
  '/ops/support',
  '/ops/support/:ticketId',
  '/ops/anomalies',
  '/ops/anomalies/:id',
  '/ops/flash-sales',
  '/ops/flash-sales/:id',
  '/ops/coupons',
  '/ops/coupons/:id',
  '/ops/approvals',
  '/ops/approvals/:id',
  '/ops/audit-logs',
  '/ops/notifications',
  '/ops/agent',
  '/ops/agent/runs/:runId',
  '/ops/traces',
  '/ops/traces/:traceId',
  '/ops/eval',
  '/ops/knowledge',
  '/ops/memories',
  '/ops/stores',
  '/ops/members',
];

describe('routeConfig', () => {
  it('declares every required §10.1 route exactly once', () => {
    const paths = routeSpecs.map((spec) => spec.path);
    expect(new Set(paths).size).toBe(paths.length);
    expect(new Set(paths)).toEqual(new Set(REQUIRED_PATHS));
    expect(paths).toHaveLength(51);
    expect(routeSpecs.every((spec) => spec.title && spec.description)).toBe(true);
  });

  it('marks all ops routes as guarded except public/auth/mall/consumer split', () => {
    const ops = routeSpecs.filter((spec) => spec.group === 'ops');
    expect(ops).toHaveLength(33);
    expect(ops.every((spec) => spec.access.kind !== 'public')).toBe(true);
    const evalRoute = routeSpecs.find((spec) => spec.path === '/ops/eval');
    expect(evalRoute?.access).toEqual({ kind: 'platform' });
  });

  it('permits no-store authenticated users on overview/store management but keeps member management store-scoped', () => {
    expect(routeSpecs.find((spec) => spec.path === '/ops')?.access).toEqual({
      kind: 'authenticatedNonPlatform',
    });
    expect(routeSpecs.find((spec) => spec.path === '/ops/stores')?.access).toEqual({
      kind: 'authenticatedNonPlatform',
    });
    expect(routeSpecs.find((spec) => spec.path === '/ops/members')?.access.kind).toBe('store');
  });
});
