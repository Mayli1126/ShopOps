import { Button, Space, Tag, Typography } from 'antd';
import { useNavigate } from 'react-router-dom';
import { findRouteSpec } from '@/app/routeConfig';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { PlaceholderPage } from '@/pages/common/PlaceholderPage';

export function OpsDashboardPage() {
  const navigate = useNavigate();
  const spec = findRouteSpec('/ops');
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const selectedStore = stores.find((store) => store.storeId === selectedStoreId);

  if (!spec) return null;

  if (stores.length === 0) {
    return (
      <StateView
        kind="empty"
        title="尚未加入或创建店铺"
        description="当前账号还没有可操作的店铺。可以创建一家店铺并成为店铺负责人，或等待其他店铺管理员邀请加入。"
        action={
          <Button type="primary" onClick={() => navigate('/ops/stores')}>
            创建/管理店铺
          </Button>
        }
      />
    );
  }

  return (
    <PlaceholderPage
      route={spec}
      extra={
        selectedStore ? (
          <Space direction="vertical">
            <Tag color="green">
              当前店铺：{selectedStore.name}（{selectedStore.role}）
            </Tag>
            <Typography.Text type="secondary">
              可前往「店铺管理」编辑店铺名称/时区，或前往「成员管理」维护成员角色。
            </Typography.Text>
          </Space>
        ) : null
      }
    />
  );
}
