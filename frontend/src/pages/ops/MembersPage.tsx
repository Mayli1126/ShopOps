import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Form,
  Input,
  Modal,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { errorMessage, isApiError } from '@/api/errors';
import { storeApi, type MemberCreateRequest, type MemberUpdateRequest } from '@/api/stores';
import type { Store, StoreMember, StoreMemberRole } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

const ROLE_OPTIONS: Array<{ value: StoreMemberRole; label: string }> = [
  { value: 'STORE_ADMIN', label: 'STORE_ADMIN（店铺负责人）' },
  { value: 'OPS', label: 'OPS（运营）' },
  { value: 'CS', label: 'CS（客服）' },
  { value: 'APPROVER', label: 'APPROVER（审批人）' },
];

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

interface MemberFormValues {
  user_id: string;
  role: StoreMemberRole;
}

function MemberFormModal({
  open,
  pending,
  error,
  currentUserId,
  existingIds,
  onCancel,
  onSubmit,
}: {
  open: boolean;
  pending: boolean;
  error: unknown;
  currentUserId?: string;
  existingIds: string[];
  onCancel: () => void;
  onSubmit: (values: MemberFormValues) => void;
}) {
  const [form] = Form.useForm<MemberFormValues>();

  useEffect(() => {
    if (open) {
      form.resetFields();
      form.setFieldsValue({ role: 'OPS' });
    }
  }, [form, open]);

  return (
    <Modal
      open={open}
      title="添加成员"
      onCancel={onCancel}
      forceRender
      footer={
        <Space>
          <Button onClick={onCancel} disabled={pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={pending}
            disabled={pending}
            data-testid="member-submit"
            onClick={() => form.submit()}
          >
            添加
          </Button>
        </Space>
      }
    >
      <Typography.Paragraph type="secondary">
        按契约输入已有用户的 UUID 与单一店铺角色；一个成员在本店仅有一个角色。
      </Typography.Paragraph>
      {error ? (
        <Alert
          type="error"
          showIcon
          data-testid="member-form-error"
          message="添加失败"
          description={errorMessage(error)}
          style={{ marginBottom: 16 }}
        />
      ) : null}
      <Form<MemberFormValues> form={form} layout="vertical" onFinish={onSubmit} disabled={pending}>
        <Form.Item
          label="用户 UUID"
          name="user_id"
          rules={[
            { required: true, message: '请输入用户 UUID' },
            { pattern: UUID_RE, message: '请输入合法的 UUID' },
            {
              validator(_, value: string | undefined) {
                const normalized = (value ?? '').trim().toLowerCase();
                if (normalized && currentUserId && normalized === currentUserId.toLowerCase()) {
                  return Promise.reject(new Error('不能把自己添加为成员'));
                }
                if (normalized && existingIds.map((id) => id.toLowerCase()).includes(normalized)) {
                  return Promise.reject(new Error('该用户已是本店成员'));
                }
                return Promise.resolve();
              },
            },
          ]}
        >
          <Input placeholder="例如 123e4567-e89b-42d3-a456-426614174000" />
        </Form.Item>
        <Form.Item label="角色" name="role" rules={[{ required: true, message: '请选择角色' }]}>
          <Select options={ROLE_OPTIONS} aria-label="成员角色" />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function MemberRowActions({
  storeId,
  member,
  canManage,
  isOwner,
  isLastActiveAdmin,
  isCurrentUser,
  onChanged,
}: {
  storeId: string;
  member: StoreMember;
  canManage: boolean;
  isOwner: boolean;
  isLastActiveAdmin: boolean;
  isCurrentUser: boolean;
  onChanged: (message: string) => Promise<void>;
}) {
  const opRef = useRef<(key: string) => Promise<unknown>>(async () => undefined);
  const operationRef = useRef<string | null>(null);
  const action = useIdempotentAction(
    `member:${storeId}:${member.user_id}:${member.role}:${member.status}`,
    (key) => opRef.current(key),
  );

  const execute = async (
    operationKey: string,
    operation: (key: string) => Promise<unknown>,
    successMessage = '成员信息已更新',
  ) => {
    if (operationRef.current !== operationKey) {
      action.reset();
      operationRef.current = operationKey;
    }
    opRef.current = operation;
    const result = await action.run();
    if (result !== undefined) {
      operationRef.current = null;
      await onChanged(successMessage);
    }
  };

  if (!canManage) {
    return (
      <Space wrap>
        <Tag>{member.role}</Tag>
        <Tag color={member.status === 'ACTIVE' ? 'green' : 'default'}>{member.status}</Tag>
      </Space>
    );
  }

  const ownerBlocked = isOwner;
  const lastAdminBlocked = isLastActiveAdmin;
  const roleBlocked = ownerBlocked || lastAdminBlocked;
  const disableBlocked =
    ownerBlocked || (member.status === 'ACTIVE' && lastAdminBlocked);
  const removeBlocked = ownerBlocked || lastAdminBlocked;

  let blockedReason: string | null = null;
  if (ownerBlocked) blockedReason = '店铺 owner 不可转让、移除或降级';
  else if (lastAdminBlocked) blockedReason = '至少保留一个 STORE_ADMIN';

  const roleDisabled = action.pending || roleBlocked;
  const error = action.error;

  return (
    <Space direction="vertical" size="small" data-testid={`member-actions-${member.user_id}`}>
      <Space wrap>
        <Select<StoreMemberRole>
          aria-label={`角色-${member.user_id}`}
          value={member.role}
          options={ROLE_OPTIONS}
          disabled={roleDisabled}
          loading={action.pending && !roleDisabled}
          style={{ minWidth: 220 }}
          onChange={(role) => {
            if (role === member.role) return;
            void execute(`role:${role}`, (key) =>
              storeApi.updateMember(storeId, member.user_id, { role }, key),
            );
          }}
        />
        <Button
          size="small"
          disabled={action.pending || disableBlocked}
          onClick={() =>
            void execute(
              `status:${member.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'}`,
              (key) =>
                storeApi.updateMember(
                  storeId,
                  member.user_id,
                  { status: member.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE' },
                  key,
                ),
            )
          }
        >
          {member.status === 'ACTIVE' ? '禁用' : '启用'}
        </Button>
        <Popconfirm
          title="确认移除成员？"
          description="移除为同步软禁用（status=DISABLED），成员将不能继续访问该店铺。"
          okText="确认移除"
          cancelText="取消"
          disabled={action.pending || removeBlocked}
          onConfirm={() =>
            execute(
              'remove',
              (key) => storeApi.removeMember(storeId, member.user_id, key),
              '成员已移除',
            )
          }
        >
          <Button size="small" danger disabled={action.pending || removeBlocked}>
            移除
          </Button>
        </Popconfirm>
      </Space>
      {blockedReason ? (
        <Typography.Text type="secondary" data-testid={`blocked-${member.user_id}`}>
          {blockedReason}
        </Typography.Text>
      ) : null}
      {isCurrentUser ? <Tag color="blue">当前用户</Tag> : null}
      {error ? (
        <Typography.Text type="danger" data-testid={`member-error-${member.user_id}`}>
          {errorMessage(error)}
        </Typography.Text>
      ) : null}
    </Space>
  );
}

export function MembersPage() {
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const refreshMe = useAuthStore((state) => state.refreshMe);
  const role = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canManage = role === 'STORE_ADMIN' && !platformAdmin;

  const [members, setMembers] = useState<StoreMember[]>([]);
  const [total, setTotal] = useState(0);
  const [store, setStore] = useState<Store | null>(null);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [addOpen, setAddOpen] = useState(false);

  const addPayload = useRef<MemberCreateRequest | null>(null);
  const addAction = useIdempotentAction(`member:add:${selectedStoreId ?? 'none'}`, async (key) => {
    if (!selectedStoreId || !addPayload.current) throw new Error('missing member payload');
    return storeApi.addMember(selectedStoreId, addPayload.current, key);
  });

  const load = useCallback(async () => {
    const storeId = useAuthStore.getState().selectedStoreId;
    if (!storeId) {
      setMembers([]);
      setTotal(0);
      setStore(null);
      return;
    }
    setLoading(true);
    setLoadError(null);
    try {
      const [page, storeInfo] = await Promise.all([
        storeApi.listMembers(storeId, { page: 1, page_size: 100 }),
        storeApi.get(storeId),
      ]);
      setMembers(page.items);
      setTotal(page.total);
      setStore(storeInfo);
    } catch (error) {
      setLoadError(error);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    setMembers([]);
    setTotal(0);
    setStore(null);
    setSuccess(null);
    setAddOpen(false);
    if (!platformAdmin && selectedStoreId) void load();
  }, [load, platformAdmin, selectedStoreId]);

  const refreshAfterMutation = useCallback(async (message: string) => {
    setSuccess(message);
    await refreshMe();
    await load();
  }, [load, refreshMe]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入成员管理"
        description="成员管理属于店铺业务操作，仅 STORE_ADMIN 可管理，其他店铺角色只读。"
      />
    );
  }

  if (!selectedStoreId) {
    return (
      <StateView
        kind="empty"
        title="请选择店铺"
        description="成员管理需要先选择并进入一个店铺。"
      />
    );
  }

  if (loading && members.length === 0) {
    return <StateView kind="loading" description="正在加载成员列表…" />;
  }
  if (loadError && members.length === 0) {
    return (
      <StateView
        kind="error"
        title="成员列表加载失败"
        error={isApiError(loadError) ? loadError : null}
        description={errorMessage(loadError)}
        onRetry={() => void load()}
      />
    );
  }

  const allMembersLoaded = total <= members.length;
  const activeAdminCount = members.filter(
    (member) => member.role === 'STORE_ADMIN' && member.status === 'ACTIVE',
  ).length;

  const columns: ColumnsType<StoreMember> = [
    {
      title: '用户 UUID',
      dataIndex: 'user_id',
      key: 'user_id',
      render: (userId: string) => (
        <Typography.Text copyable={{ text: userId }}>{userId}</Typography.Text>
      ),
    },
    {
      title: '角色与状态',
      key: 'role_status',
      render: (_: unknown, member) => {
        const isOwner = store?.owner_id === member.user_id;
        const isLastActiveAdmin =
          allMembersLoaded &&
          member.role === 'STORE_ADMIN' &&
          member.status === 'ACTIVE' &&
          activeAdminCount === 1;
        return (
          <MemberRowActions
            storeId={selectedStoreId}
            member={member}
            canManage={canManage}
            isOwner={isOwner}
            isLastActiveAdmin={isLastActiveAdmin}
            isCurrentUser={member.user_id === user?.id}
            onChanged={refreshAfterMutation}
          />
        );
      },
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      render: (status: string) => (
        <Tag color={status === 'ACTIVE' ? 'green' : 'default'}>{status}</Tag>
      ),
    },
  ];

  const handleAddSubmit = async (values: MemberFormValues) => {
    addPayload.current = {
      user_id: values.user_id.trim().toLowerCase(),
      role: values.role,
    };
    const result = await addAction.run();
    if (result) {
      setAddOpen(false);
      addAction.reset();
      await refreshAfterMutation('成员已添加');
    }
  };

  return (
    <div data-testid="members-page">
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
          <div>
            <Typography.Title level={2}>成员管理</Typography.Title>
            <Typography.Paragraph type="secondary">
              {store ? `当前店铺：${store.name} · ` : ''}
              当前角色：{role ?? '未知'}。
              {canManage
                ? 'STORE_ADMIN 可管理成员；不能移除/降级 owner，也不能移除/降级最后一个 STORE_ADMIN。'
                : '仅 STORE_ADMIN 可管理成员，当前页面为只读。'}
            </Typography.Paragraph>
          </div>
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => void load()} loading={loading}>
              刷新
            </Button>
            {canManage ? (
              <Button
                type="primary"
                icon={<PlusOutlined />}
                data-testid="add-member"
                onClick={() => {
                  addAction.reset();
                  setAddOpen(true);
                }}
              >
                添加成员
              </Button>
            ) : null}
          </Space>
        </div>

        {success ? <Alert type="success" showIcon message={success} data-testid="members-success" /> : null}
        {loadError ? (
          <Alert
            type="error"
            showIcon
            message="列表刷新失败"
            description={errorMessage(loadError)}
            data-testid="members-load-error"
          />
        ) : null}

        {members.length === 0 ? (
          <StateView
            kind="empty"
            title="暂无成员"
            description="当前店铺还没有成员记录。"
            action={
              canManage ? (
                <Button type="primary" onClick={() => setAddOpen(true)}>
                  添加成员
                </Button>
              ) : null
            }
          />
        ) : (
          <Table<StoreMember>
            rowKey="user_id"
            columns={columns}
            dataSource={members}
            loading={loading}
            pagination={false}
            scroll={{ x: 900 }}
          />
        )}
        {!allMembersLoaded ? (
          <Typography.Text type="secondary">
            当前仅加载前 {members.length} 名成员，共 {total} 名；最后管理员保护仍由后端最终校验。
          </Typography.Text>
        ) : null}
      </Space>

      <MemberFormModal
        open={addOpen}
        pending={addAction.pending}
        error={addAction.error}
        currentUserId={user?.id}
        existingIds={members.map((member) => member.user_id)}
        onCancel={() => {
          if (addAction.pending) return;
          setAddOpen(false);
        }}
        onSubmit={(values) => void handleAddSubmit(values)}
      />
    </div>
  );
}
