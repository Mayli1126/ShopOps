import {
  AuditOutlined,
  BookOutlined,
  CustomerServiceOutlined,
  DatabaseOutlined,
  InboxOutlined,
  RobotOutlined,
  ShoppingOutlined,
} from '@ant-design/icons';
import { Button, Card, Col, Row, Space, Tag, Typography } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';

const QUICK_ENTRIES = [
  {
    path: '/ops/agent',
    title: 'Agent 工作台',
    desc: '下发运营任务，自动路由单专家或多专家协作，实时查看 SSE 轨迹与检查点。',
    icon: <RobotOutlined />,
    primary: true,
  },
  {
    path: '/ops/knowledge',
    title: '知识库',
    desc: '维护本店政策、SOP 与合规规则文档，支持发布、重建索引与 RAG 冲突检测。',
    icon: <BookOutlined />,
  },
  {
    path: '/ops/memories',
    title: '长期记忆',
    desc: '记录店铺专属偏好与历史错例复盘，供 Agent 制定方案时参考。',
    icon: <DatabaseOutlined />,
  },
  {
    path: '/ops/approvals',
    title: '审批与确认',
    desc: '处理 Agent 或运营提交的写操作提案；高风险动作必须经人工审批通过。',
    icon: <AuditOutlined />,
  },
  {
    path: '/ops/support',
    title: '客服工单',
    desc: '接待买家转人工会话、回复工单，并配置本店 AI 客服欢迎语与规则。',
    icon: <CustomerServiceOutlined />,
  },
  {
    path: '/ops/inventory',
    title: '库存与商品',
    desc: '查看可售库存、低库存预警、采购单与商品合规状态。',
    icon: <InboxOutlined />,
  },
  {
    path: '/ops/orders',
    title: '订单与售后',
    desc: '管理本店订单履约、发货与退款退货流程。',
    icon: <ShoppingOutlined />,
  },
];

export function OpsDashboardPage() {
  usePageTitle('运营概览 - ShopOps 运营端', '店铺运营工作台入口与快捷导航。');
  const navigate = useNavigate();
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const selectedStore = stores.find((store) => store.storeId === selectedStoreId);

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
    <Space direction="vertical" size={20} style={{ width: '100%' }}>
      <Card>
        <div
          style={{
            display: 'flex',
            justifyContent: 'space-between',
            alignItems: 'center',
            gap: 16,
            flexWrap: 'wrap',
          }}
        >
          <div>
            <Space size={8} wrap style={{ marginBottom: 6 }}>
              <Typography.Title level={4} style={{ margin: 0 }}>
                {selectedStore?.name ?? '运营工作台'}
              </Typography.Title>
              {selectedStore ? <Tag>{selectedStore.role}</Tag> : null}
            </Space>
            <Typography.Text type="secondary">
              从智能运营 Agent 发起任务，或直接进入业务模块处理商品、库存、订单、客服与审批。
            </Typography.Text>
          </div>
          <Button type="primary" size="large" icon={<RobotOutlined />} onClick={() => navigate('/ops/agent')}>
            进入 Agent 工作台
          </Button>
        </div>
      </Card>

      <Row gutter={[16, 16]}>
        {QUICK_ENTRIES.map((entry) => (
          <Col key={entry.path} xs={24} sm={12} lg={8}>
            <Card
              hoverable
              size="small"
              onClick={() => navigate(entry.path)}
              style={{
                height: '100%',
                borderColor: entry.primary ? '#0a0a0a' : undefined,
              }}
            >
              <Space direction="vertical" size={8} style={{ width: '100%' }}>
                <Space size={8}>
                  <span style={{ fontSize: 16, color: '#0a0a0a' }}>{entry.icon}</span>
                  <Typography.Text strong style={{ fontSize: 14 }}>
                    {entry.title}
                  </Typography.Text>
                </Space>
                <Typography.Text type="secondary" style={{ fontSize: 12, lineHeight: 1.6 }}>
                  {entry.desc}
                </Typography.Text>
              </Space>
            </Card>
          </Col>
        ))}
      </Row>
    </Space>
  );
}
