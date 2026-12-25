import { Tag } from 'antd';
import { findRouteSpec } from '@/app/routeConfig';
import { useAuthStore } from '@/auth/authStore';
import { PlaceholderPage } from '@/pages/common/PlaceholderPage';

export function OpsDashboardPage() {
  const spec = findRouteSpec('/ops');
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const selectedStore = stores.find((store) => store.storeId === selectedStoreId);
  if (!spec) return null;
  return (
    <PlaceholderPage
      route={spec}
      extra={
        selectedStore ? (
          <Tag color="green">
            当前店铺：{selectedStore.name}（{selectedStore.role}）
          </Tag>
        ) : null
      }
    />
  );
}
