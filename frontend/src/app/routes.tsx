import type { ReactNode } from 'react';
import type { RouteObject } from 'react-router-dom';
import { AUTH_ROUTE_SPECS, CONSUMER_ROUTE_SPECS, MALL_ROUTE_SPECS, OPS_ROUTE_SPECS, type RouteSpec } from './routeConfig';
import { AppShell } from '@/layouts/AppShell';
import { AuthLayout } from '@/layouts/AuthLayout';
import { MallLayout } from '@/layouts/MallLayout';
import { LoginPage } from '@/pages/auth/LoginPage';
import { RegisterPage } from '@/pages/auth/RegisterPage';
import { NotFoundPage } from '@/pages/common/NotFoundPage';
import { PlaceholderPage } from '@/pages/common/PlaceholderPage';
import { MallHomePage } from '@/pages/mall/MallHomePage';
import { CategoryPage } from '@/pages/mall/CategoryPage';
import { SearchPage } from '@/pages/mall/SearchPage';
import { ProductDetailPage } from '@/pages/mall/ProductDetailPage';
import { CartPage } from '@/pages/consumer/CartPage';
import { AddressPage } from '@/pages/consumer/AddressPage';
import { CheckoutPage } from '@/pages/consumer/CheckoutPage';
import { OrdersPage } from '@/pages/consumer/OrdersPage';
import { OrderDetailPage } from '@/pages/consumer/OrderDetailPage';
import { OpsAgentPage } from '@/pages/ops/OpsAgentPage';
import { OpsAgentRunDetailPage } from '@/pages/ops/OpsAgentRunDetailPage';
import { OpsKnowledgePage } from '@/pages/ops/OpsKnowledgePage';
import { OpsMemoriesPage } from '@/pages/ops/OpsMemoriesPage';
import { OpsDashboardPage } from '@/pages/ops/OpsDashboardPage';
import { StoresPage } from '@/pages/ops/StoresPage';
import { MembersPage } from '@/pages/ops/MembersPage';
import { ApprovalsPage } from '@/pages/ops/ApprovalsPage';
import { ApprovalDetailPage } from '@/pages/ops/ApprovalDetailPage';
import { OpsOrdersPage } from '@/pages/ops/OpsOrdersPage';
import { OpsOrderDetailPage } from '@/pages/ops/OpsOrderDetailPage';
import { OpsRefundsPage } from '@/pages/ops/OpsRefundsPage';
import { OpsRefundDetailPage } from '@/pages/ops/OpsRefundDetailPage';
import { OpsProductsPage } from '@/pages/ops/OpsProductsPage';
import { OpsProductDetailPage } from '@/pages/ops/OpsProductDetailPage';
import { OpsInventoryPage } from '@/pages/ops/OpsInventoryPage';
import { OpsInventoryAlertsPage } from '@/pages/ops/OpsInventoryAlertsPage';
import { OpsPurchaseOrdersPage } from '@/pages/ops/OpsPurchaseOrdersPage';
import { OpsAdsPage } from '@/pages/ops/OpsAdsPage';
import { OpsAdsImportsPage } from '@/pages/ops/OpsAdsImportsPage';
import { OpsSupportPage } from '@/pages/ops/OpsSupportPage';
import { OpsSupportDetailPage } from '@/pages/ops/OpsSupportDetailPage';
import { OpsNotificationsPage } from '@/pages/ops/OpsNotificationsPage';
import { OpsAnomaliesPage } from '@/pages/ops/OpsAnomaliesPage';
import { OpsAnomalyDetailPage } from '@/pages/ops/OpsAnomalyDetailPage';
import { OpsAuditLogsPage } from '@/pages/ops/OpsAuditLogsPage';
import { SupportPage } from '@/pages/consumer/SupportPage';
import { SupportDetailPage } from '@/pages/consumer/SupportDetailPage';
import { NotificationsPage } from '@/pages/consumer/NotificationsPage';
import { FlashSalesPage } from '@/pages/mall/FlashSalesPage';
import { FlashSaleDetailPage } from '@/pages/mall/FlashSaleDetailPage';
import { CouponsPage } from '@/pages/mall/CouponsPage';
import { MyCouponsPage } from '@/pages/consumer/MyCouponsPage';
import { OpsFlashSalesPage } from '@/pages/ops/OpsFlashSalesPage';
import { OpsFlashSaleDetailPage } from '@/pages/ops/OpsFlashSaleDetailPage';
import { OpsCouponsPage } from '@/pages/ops/OpsCouponsPage';
import { OpsCouponDetailPage } from '@/pages/ops/OpsCouponDetailPage';
import { PublicOnly } from '@/components/guards/PublicOnly';
import { RequireAccess } from '@/components/guards/RequireAccess';
import { RequireAuth } from '@/components/guards/RequireAuth';
import type { RouteAccess } from '@/types';

function pageForSpec(spec: RouteSpec): ReactNode {
  if (spec.path === '/') return <MallHomePage />;
  if (spec.path === '/category/:categoryId') return <CategoryPage />;
  if (spec.path === '/search') return <SearchPage />;
  if (spec.path === '/products/:id') return <ProductDetailPage />;
  if (spec.path === '/flash-sales') return <FlashSalesPage />;
  if (spec.path === '/flash-sales/:activityId') return <FlashSaleDetailPage />;
  if (spec.path === '/coupons') return <CouponsPage />;
  if (spec.path === '/cart') return <CartPage />;
  if (spec.path === '/addresses') return <AddressPage />;
  if (spec.path === '/checkout') return <CheckoutPage />;
  if (spec.path === '/orders') return <OrdersPage />;
  if (spec.path === '/orders/:id') return <OrderDetailPage />;
  if (spec.path === '/my-coupons') return <MyCouponsPage />;
  if (spec.path === '/notifications') return <NotificationsPage />;
  if (spec.path === '/support') return <SupportPage />;
  if (spec.path === '/support/:ticketId') return <SupportDetailPage />;
  if (spec.path === '/ops') return <OpsDashboardPage />;
  if (spec.path === '/ops/agent') return <OpsAgentPage />;
  if (spec.path === '/ops/agent/runs/:runId') return <OpsAgentRunDetailPage />;
  if (spec.path === '/ops/knowledge') return <OpsKnowledgePage />;
  if (spec.path === '/ops/memories') return <OpsMemoriesPage />;
  if (spec.path === '/ops/stores') return <StoresPage />;
  if (spec.path === '/ops/members') return <MembersPage />;
  if (spec.path === '/ops/approvals') return <ApprovalsPage />;
  if (spec.path === '/ops/approvals/:id') return <ApprovalDetailPage />;
  if (spec.path === '/ops/orders') return <OpsOrdersPage />;
  if (spec.path === '/ops/orders/:id') return <OpsOrderDetailPage />;
  if (spec.path === '/ops/refunds') return <OpsRefundsPage />;
  if (spec.path === '/ops/refunds/:id') return <OpsRefundDetailPage />;
  if (spec.path === '/ops/products') return <OpsProductsPage />;
  if (spec.path === '/ops/products/:id') return <OpsProductDetailPage />;
  if (spec.path === '/ops/inventory') return <OpsInventoryPage />;
  if (spec.path === '/ops/inventory/alerts') return <OpsInventoryAlertsPage />;
  if (spec.path === '/ops/purchase-orders') return <OpsPurchaseOrdersPage />;
  if (spec.path === '/ops/ads') return <OpsAdsPage />;
  if (spec.path === '/ops/ads/imports') return <OpsAdsImportsPage />;
  if (spec.path === '/ops/support') return <OpsSupportPage />;
  if (spec.path === '/ops/support/:ticketId') return <OpsSupportDetailPage />;
  if (spec.path === '/ops/notifications') return <OpsNotificationsPage />;
  if (spec.path === '/ops/anomalies') return <OpsAnomaliesPage />;
  if (spec.path === '/ops/anomalies/:id') return <OpsAnomalyDetailPage />;
  if (spec.path === '/ops/audit-logs') return <OpsAuditLogsPage />;
  if (spec.path === '/ops/flash-sales') return <OpsFlashSalesPage />;
  if (spec.path === '/ops/flash-sales/:id') return <OpsFlashSaleDetailPage />;
  if (spec.path === '/ops/coupons') return <OpsCouponsPage />;
  if (spec.path === '/ops/coupons/:id') return <OpsCouponDetailPage />;
  return <PlaceholderPage route={spec} />;
}

const mallChildren: RouteObject[] = [
  ...MALL_ROUTE_SPECS.map((spec): RouteObject =>
    spec.path === '/'
      ? { index: true, element: pageForSpec(spec) }
      : { path: spec.path.replace(/^\//, ''), element: pageForSpec(spec) },
  ),
  ...CONSUMER_ROUTE_SPECS.map((spec): RouteObject => ({
    path: spec.path.replace(/^\//, ''),
    element: <RequireAuth>{pageForSpec(spec)}</RequireAuth>,
  })),
  { path: '*', element: <NotFoundPage /> },
];

const STORE_BUSINESS_ACCESS: RouteAccess = {
  kind: 'store',
  roles: ['STORE_ADMIN', 'OPS', 'CS', 'APPROVER'],
};

const opsChildren: RouteObject[] = [
  ...OPS_ROUTE_SPECS.map((spec): RouteObject => {
    const relative = spec.path === '/ops' ? '' : spec.path.replace(/^\/ops\//, '');
    const element = (
      <RequireAccess access={spec.access}>{pageForSpec(spec)}</RequireAccess>
    );
    return spec.path === '/ops'
      ? { index: true, element }
      : { path: relative, element };
  }),
  {
    path: 'procurement',
    element: (
      <RequireAccess access={STORE_BUSINESS_ACCESS}>
        <OpsPurchaseOrdersPage />
      </RequireAccess>
    ),
  },
  { path: '*', element: <NotFoundPage /> },
];

const authElements: Record<string, ReactNode> = {
  '/login': <LoginPage />,
  '/register': <RegisterPage />,
};

export const routeObjects: RouteObject[] = [
  ...AUTH_ROUTE_SPECS.map((spec): RouteObject => ({
    path: spec.path,
    element: (
      <PublicOnly>
        <AuthLayout>{authElements[spec.path]}</AuthLayout>
      </PublicOnly>
    ),
  })),
  {
    element: <MallLayout />,
    children: mallChildren,
  },
  {
    path: '/ops',
    element: (
      <RequireAuth>
        <AppShell />
      </RequireAuth>
    ),
    children: opsChildren,
  },
  { path: '*', element: <NotFoundPage /> },
];
