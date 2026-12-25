import { Select, Tag, Typography } from 'antd';
import { ShopOutlined } from '@ant-design/icons';
import { useAuthStore } from '@/auth/authStore';

export function StoreSwitcher() {
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const selectStore = useAuthStore((state) => state.selectStore);

  if (stores.length === 0) {
    return (
      <Tag icon={<ShopOutlined />} color="default">
        未加入店铺
      </Tag>
    );
  }

  return (
    <Typography.Text type="secondary" style={{ display: 'inline-flex', alignItems: 'center', gap: 8 }}>
      <ShopOutlined />
      <Select
        aria-label="切换店铺"
        value={selectedStoreId ?? undefined}
        placeholder="选择店铺"
        style={{ minWidth: 220 }}
        onChange={selectStore}
        options={stores.map((store) => ({
          value: store.storeId,
          label: `${store.name}（${store.role}）`,
        }))}
      />
    </Typography.Text>
  );
}
