import { useCallback, useEffect, useState } from 'react';
import {
  BookOutlined,
  PlusOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Drawer,
  Empty,
  Form,
  Input,
  InputNumber,
  List,
  Modal,
  Pagination,
  Popconfirm,
  Select,
  Space,
  Table,
  Tabs,
  Tag,
  Typography,
  message,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import {
  knowledgeApi,
  type KnowledgeChunk,
  type KnowledgeDocType,
  type KnowledgeDocument,
  type KnowledgeDocumentStatus,
  type KnowledgeSearchItem,
} from '@/api/knowledge';
import { errorMessage } from '@/api/errors';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  KNOWLEDGE_DOC_TYPE_LABELS,
  KNOWLEDGE_STATUS_COLORS,
  KNOWLEDGE_STATUS_LABELS,
  formatDateTime,
} from './agentUtils';

const DOC_TYPE_OPTIONS = (Object.entries(KNOWLEDGE_DOC_TYPE_LABELS) as [KnowledgeDocType, string][]).map(
  ([value, label]) => ({ value, label }),
);

const STATUS_OPTIONS = (Object.entries(KNOWLEDGE_STATUS_LABELS) as [KnowledgeDocumentStatus, string][]).map(
  ([value, label]) => ({ value, label }),
);

interface DocFormValues {
  doc_type: KnowledgeDocType;
  title: string;
  version: string;
  source?: string;
  content: string;
}

export function OpsKnowledgePage() {
  usePageTitle('知识库 - ShopOps 运营端', '管理店铺/全局规则文档并测试 RAG 检索与规则冲突提示。');
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const canManage = platformAdmin || storeRole === 'STORE_ADMIN' || storeRole === 'OPS';

  const [items, setItems] = useState<KnowledgeDocument[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(10);
  const [docTypeFilter, setDocTypeFilter] = useState<KnowledgeDocType | undefined>();
  const [statusFilter, setStatusFilter] = useState<KnowledgeDocumentStatus | undefined>();
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);

  const [modalOpen, setModalOpen] = useState(false);
  const [editingDoc, setEditingDoc] = useState<KnowledgeDocument | null>(null);
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm<DocFormValues>();

  const [chunksDoc, setChunksDoc] = useState<KnowledgeDocument | null>(null);
  const [chunks, setChunks] = useState<KnowledgeChunk[]>([]);
  const [chunksLoading, setChunksLoading] = useState(false);

  const [searchQuery, setSearchQuery] = useState('');
  const [searchDocType, setSearchDocType] = useState<KnowledgeDocType | undefined>();
  const [searchTopK, setSearchTopK] = useState(5);
  const [searching, setSearching] = useState(false);
  const [searchResults, setSearchResults] = useState<KnowledgeSearchItem[] | null>(null);
  const [searchError, setSearchError] = useState<string | null>(null);

  const fetchDocuments = useCallback(
    async (signal?: AbortSignal) => {
      if (!platformAdmin && !selectedStoreId) {
        setItems([]);
        setTotal(0);
        return;
      }
      setLoading(true);
      setLoadError(null);
      try {
        const res = await knowledgeApi.listDocuments(
          {
            store_id: platformAdmin ? undefined : (selectedStoreId ?? undefined),
            doc_type: docTypeFilter,
            status: statusFilter,
            page,
            page_size: pageSize,
          },
          signal,
        );
        setItems(res.items ?? []);
        setTotal(res.total ?? 0);
      } catch (err) {
        if (signal?.aborted) return;
        setLoadError(errorMessage(err));
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [docTypeFilter, page, pageSize, platformAdmin, selectedStoreId, statusFilter],
  );

  useEffect(() => {
    const controller = new AbortController();
    void fetchDocuments(controller.signal);
    return () => controller.abort();
  }, [fetchDocuments]);

  const openCreateModal = () => {
    setEditingDoc(null);
    form.resetFields();
    form.setFieldsValue({ doc_type: 'POLICY', version: 'v1' });
    setModalOpen(true);
  };

  const openEditModal = (doc: KnowledgeDocument) => {
    setEditingDoc(doc);
    form.setFieldsValue({
      doc_type: doc.doc_type,
      title: doc.title,
      version: doc.version,
      source: doc.source ?? '',
      content: doc.content,
    });
    setModalOpen(true);
  };

  const handleSave = async () => {
    const values = await form.validateFields();
    setSaving(true);
    try {
      if (editingDoc) {
        await knowledgeApi.updateDocument(editingDoc.document_id, {
          doc_type: values.doc_type,
          title: values.title.trim(),
          content: values.content,
          source: values.source?.trim() || null,
        });
        void message.success('文档已更新');
      } else {
        await knowledgeApi.createDocument({
          store_id: platformAdmin ? null : selectedStoreId,
          doc_type: values.doc_type,
          title: values.title.trim(),
          version: values.version.trim(),
          source: values.source?.trim() || null,
          content: values.content,
        });
        void message.success('草稿已创建');
      }
      setModalOpen(false);
      await fetchDocuments();
    } catch (err) {
      void message.error(errorMessage(err));
    } finally {
      setSaving(false);
    }
  };

  const runAction = async (label: string, fn: () => Promise<unknown>) => {
    try {
      await fn();
      void message.success(`${label}成功`);
      await fetchDocuments();
    } catch (err) {
      void message.error(errorMessage(err));
    }
  };

  const openChunksDrawer = async (doc: KnowledgeDocument) => {
    setChunksDoc(doc);
    setChunksLoading(true);
    try {
      const res = await knowledgeApi.listChunks(doc.document_id);
      setChunks(res.items ?? []);
    } catch (err) {
      void message.error(errorMessage(err));
      setChunks([]);
    } finally {
      setChunksLoading(false);
    }
  };

  const handleSearch = async () => {
    const trimmed = searchQuery.trim();
    if (!trimmed) {
      setSearchError('请输入检索问题或关键词。');
      return;
    }
    setSearching(true);
    setSearchError(null);
    try {
      const res = await knowledgeApi.search({
        query: trimmed,
        store_id: platformAdmin ? null : selectedStoreId,
        doc_type: searchDocType,
        top_k: searchTopK,
      });
      setSearchResults(res.items ?? []);
    } catch (err) {
      setSearchError(errorMessage(err));
    } finally {
      setSearching(false);
    }
  };

  const columns: ColumnsType<KnowledgeDocument> = [
    {
      title: '标题',
      dataIndex: 'title',
      key: 'title',
      render: (title: string, record) => (
        <div>
          <Typography.Text strong>{title}</Typography.Text>
          <div style={{ fontSize: 12, color: '#71717a' }}>
            版本 {record.version}
            {record.source ? ` · 来源 ${record.source}` : ''}
          </div>
        </div>
      ),
    },
    {
      title: '作用域',
      dataIndex: 'store_id',
      key: 'store_id',
      width: 96,
      render: (storeId: string | null) => (
        <Tag color={storeId ? 'default' : 'blue'}>{storeId ? '本店' : '全局'}</Tag>
      ),
    },
    {
      title: '类型',
      dataIndex: 'doc_type',
      key: 'doc_type',
      width: 120,
      render: (docType: KnowledgeDocType) => KNOWLEDGE_DOC_TYPE_LABELS[docType] ?? docType,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 96,
      render: (status: KnowledgeDocumentStatus) => (
        <Tag color={KNOWLEDGE_STATUS_COLORS[status]}>{KNOWLEDGE_STATUS_LABELS[status]}</Tag>
      ),
    },
    {
      title: '更新时间',
      dataIndex: 'updated_at',
      key: 'updated_at',
      width: 170,
      render: (value?: string | null) => (
        <span className="tabular-nums" style={{ fontSize: 12, color: '#52525b' }}>
          {formatDateTime(value)}
        </span>
      ),
    },
    {
      title: '操作',
      key: 'actions',
      width: 240,
      render: (_, record) => (
        <Space size={4} wrap>
          <Button type="link" size="small" onClick={() => void openChunksDrawer(record)}>
            切片
          </Button>
          {canManage && record.status !== 'ARCHIVED' ? (
            <Button type="link" size="small" onClick={() => openEditModal(record)}>
              编辑
            </Button>
          ) : null}
          {canManage && record.status === 'DRAFT' ? (
            <Button
              type="link"
              size="small"
              onClick={() => void runAction('发布', () => knowledgeApi.publishDocument(record.document_id))}
            >
              发布
            </Button>
          ) : null}
          {canManage && record.status === 'PUBLISHED' ? (
            <Button
              type="link"
              size="small"
              onClick={() => void runAction('重建索引', () => knowledgeApi.reindexDocument(record.document_id))}
            >
              重建索引
            </Button>
          ) : null}
          {canManage && record.status !== 'ARCHIVED' ? (
            <Popconfirm
              title="确认归档该文档？"
              description="归档后将不再参与 RAG 检索。"
              onConfirm={() => void runAction('归档', () => knowledgeApi.archiveDocument(record.document_id))}
            >
              <Button type="link" size="small" danger>
                归档
              </Button>
            </Popconfirm>
          ) : null}
        </Space>
      ),
    },
  ];

  return (
    <Space direction="vertical" size={18} style={{ width: '100%' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={4} style={{ margin: 0, display: 'flex', alignItems: 'center', gap: 8 }}>
            <BookOutlined />
            {platformAdmin ? '全局知识库' : '店铺知识库'}
          </Typography.Title>
          <Typography.Text type="secondary">
            {platformAdmin
              ? '管理全平台通用政策与合规规则。'
              : '管理本店专属政策/SOP/售后话术；同名冲突时本店规则自动覆盖全局规则。'}
          </Typography.Text>
        </div>
        {canManage ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={openCreateModal}>
            新建知识文档
          </Button>
        ) : null}
      </div>

      {!platformAdmin && !selectedStoreId ? (
        <Alert type="info" showIcon message="请先在顶部选择一个店铺以查看或管理店铺知识。" />
      ) : null}

      <Card size="small">
        <Tabs
          items={[
            {
              key: 'docs',
              label: `知识文档 (${total})`,
              children: (
                <Space direction="vertical" size={14} style={{ width: '100%' }}>
                  <Space wrap>
                    <Select
                      allowClear
                      placeholder="全部类型"
                      value={docTypeFilter}
                      onChange={(value) => {
                        setDocTypeFilter(value);
                        setPage(1);
                      }}
                      options={DOC_TYPE_OPTIONS}
                      style={{ width: 150 }}
                    />
                    <Select
                      allowClear
                      placeholder="全部状态"
                      value={statusFilter}
                      onChange={(value) => {
                        setStatusFilter(value);
                        setPage(1);
                      }}
                      options={STATUS_OPTIONS}
                      style={{ width: 130 }}
                    />
                    <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void fetchDocuments()}>
                      刷新
                    </Button>
                  </Space>
                  {loadError ? <Alert type="error" showIcon message={loadError} /> : null}
                  <Table<KnowledgeDocument>
                    rowKey="document_id"
                    loading={loading}
                    columns={columns}
                    dataSource={items}
                    pagination={false}
                    locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无知识文档" /> }}
                  />
                  {total > 0 ? (
                    <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
                      <Pagination
                        current={page}
                        pageSize={pageSize}
                        total={total}
                        onChange={(nextPage, nextSize) => {
                          setPage(nextPage);
                          setPageSize(nextSize);
                        }}
                      />
                    </div>
                  ) : null}
                </Space>
              ),
            },
            {
              key: 'search',
              label: 'RAG 检索测试',
              children: (
                <Space direction="vertical" size={14} style={{ width: '100%' }}>
                  <Space.Compact style={{ width: '100%' }}>
                    <Input
                      value={searchQuery}
                      onChange={(event) => setSearchQuery(event.target.value)}
                      placeholder="输入测试问题，例如：七天无理由退货条件 / 大促赠品规则"
                      onPressEnter={() => void handleSearch()}
                    />
                    <Select
                      allowClear
                      placeholder="类型"
                      value={searchDocType}
                      onChange={setSearchDocType}
                      options={DOC_TYPE_OPTIONS}
                      style={{ width: 140 }}
                    />
                    <InputNumber
                      min={1}
                      max={20}
                      value={searchTopK}
                      onChange={(value) => setSearchTopK(value ?? 5)}
                      prefix="Top"
                      style={{ width: 100 }}
                    />
                    <Button
                      type="primary"
                      icon={<SearchOutlined />}
                      loading={searching}
                      onClick={() => void handleSearch()}
                    >
                      检索
                    </Button>
                  </Space.Compact>
                  {searchError ? <Alert type="error" showIcon message={searchError} /> : null}
                  {searchResults !== null ? (
                    <List
                      bordered
                      dataSource={searchResults}
                      locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="未命中相关知识片段" /> }}
                      renderItem={(item) => (
                        <List.Item>
                          <div style={{ width: '100%' }}>
                            <Space wrap style={{ marginBottom: 6 }}>
                              <Typography.Text strong>{item.title}</Typography.Text>
                              <Tag>{KNOWLEDGE_DOC_TYPE_LABELS[item.doc_type] ?? item.doc_type}</Tag>
                              <Tag>v{item.document_version} · #{item.chunk_no}</Tag>
                              <Tag color="default">得分 {item.score.toFixed(3)}</Tag>
                              {item.scope_override ? (
                                <Tag color="blue">本店覆盖全局</Tag>
                              ) : null}
                              {item.conflict ? (
                                <Tag color="warning">检测到规则冲突</Tag>
                              ) : null}
                            </Space>
                            <Typography.Paragraph style={{ marginBottom: 0, whiteSpace: 'pre-wrap' }}>
                              {item.content}
                            </Typography.Paragraph>
                          </div>
                        </List.Item>
                      )}
                    />
                  ) : null}
                </Space>
              ),
            },
          ]}
        />
      </Card>

      <Modal
        title={editingDoc ? '编辑知识文档' : '新建知识文档（草稿）'}
        open={modalOpen}
        onCancel={() => setModalOpen(false)}
        onOk={() => void handleSave()}
        confirmLoading={saving}
        width={680}
        destroyOnHidden
      >
        <Form form={form} layout="vertical">
          <Form.Item name="title" label="标题" rules={[{ required: true, message: '请输入标题' }]}>
            <Input maxLength={255} placeholder="例如：退换货与签收规则" />
          </Form.Item>
          <Space size={16} style={{ width: '100%' }}>
            <Form.Item name="doc_type" label="文档类型" rules={[{ required: true }]} style={{ width: 200 }}>
              <Select options={DOC_TYPE_OPTIONS} />
            </Form.Item>
            <Form.Item name="version" label="版本号" rules={[{ required: true, message: '请输入版本号' }]} style={{ width: 140 }}>
              <Input maxLength={64} disabled={Boolean(editingDoc)} placeholder="v1" />
            </Form.Item>
            <Form.Item name="source" label="来源（可选）" style={{ flex: 1 }}>
              <Input maxLength={255} placeholder="运营部整理 / 官方规则" />
            </Form.Item>
          </Space>
          <Form.Item name="content" label="正文内容" rules={[{ required: true, message: '请输入正文内容' }]}>
            <Input.TextArea rows={8} placeholder="填写真实可执行的规则、SOP 或售后政策文本..." />
          </Form.Item>
        </Form>
      </Modal>

      <Drawer
        title={chunksDoc ? `文档切片 · ${chunksDoc.title}` : '文档切片'}
        open={Boolean(chunksDoc)}
        onClose={() => setChunksDoc(null)}
        width={560}
      >
        <List
          loading={chunksLoading}
          dataSource={chunks}
          locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无切片（草稿需发布后切分索引）" /> }}
          renderItem={(chunk) => (
            <List.Item>
              <div style={{ width: '100%' }}>
                <Space style={{ marginBottom: 4 }}>
                  <Tag>#{chunk.chunk_no}</Tag>
                  <Tag>{chunk.vector_status || 'PENDING'}</Tag>
                  {typeof chunk.token_count === 'number' ? (
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                      {chunk.token_count} tokens
                    </Typography.Text>
                  ) : null}
                </Space>
                <Typography.Paragraph style={{ marginBottom: 0, whiteSpace: 'pre-wrap' }}>
                  {chunk.content}
                </Typography.Paragraph>
              </div>
            </List.Item>
          )}
        />
      </Drawer>
    </Space>
  );
}
