import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { OpsKnowledgePage } from './OpsKnowledgePage';

vi.mock('@/api/knowledge', () => ({
  knowledgeApi: {
    listDocuments: vi.fn(),
    createDocument: vi.fn(),
    updateDocument: vi.fn(),
    publishDocument: vi.fn(),
    archiveDocument: vi.fn(),
    reindexDocument: vi.fn(),
    listChunks: vi.fn(),
    search: vi.fn(),
  },
}));

import { knowledgeApi } from '@/api/knowledge';

const knowledgeMock = vi.mocked(knowledgeApi);

describe('OpsKnowledgePage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'admin', platform_role: 'USER' },
      stores: [{ storeId: 'store-1', name: '演示店铺 01', role: 'STORE_ADMIN' }],
      selectedStoreId: 'store-1',
    });
  });

  afterEach(() => {
    cleanup();
  });

  it('shows documents and highlights scope_override / conflict in RAG search test', async () => {
    knowledgeMock.listDocuments.mockResolvedValue({
      items: [
        {
          document_id: 'doc-1',
          store_id: 'store-1',
          scope_key: 'store-1',
          doc_type: 'POLICY',
          title: '本店退换货政策',
          version: 'v1',
          status: 'PUBLISHED',
          content: '支持 15 天无理由退货。',
        },
      ],
      total: 1,
      page: 1,
      page_size: 10,
    });
    knowledgeMock.search.mockResolvedValue({
      query: '退货',
      items: [
        {
          chunk_id: 'chk-1',
          document_id: 'doc-1',
          document_version: 'v1',
          chunk_no: 1,
          title: '本店退换货政策',
          doc_type: 'POLICY',
          content: '支持 15 天无理由退货。',
          score: 0.912,
          scope_override: true,
          conflict: true,
        },
      ],
    });

    render(
      <MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <OpsKnowledgePage />
      </MemoryRouter>,
    );

    expect(await screen.findByText('本店退换货政策')).toBeTruthy();

    fireEvent.click(screen.getByText('RAG 检索测试'));
    const input = await screen.findByPlaceholderText(/输入测试问题/);
    fireEvent.change(input, { target: { value: '退货' } });
    fireEvent.click(screen.getByRole('button', { name: /检\s*索/ }));

    await waitFor(() => {
      expect(knowledgeMock.search).toHaveBeenCalledWith({
        query: '退货',
        store_id: 'store-1',
        doc_type: undefined,
        top_k: 5,
      });
    });
    expect(await screen.findByText('本店覆盖全局')).toBeTruthy();
    expect(screen.getByText('检测到规则冲突')).toBeTruthy();
  });
});
