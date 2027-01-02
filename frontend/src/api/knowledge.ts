import { apiData } from './client';
import { newIdempotencyKey } from './ids';
import type { PageData } from './types';

export type KnowledgeDocType = 'POLICY' | 'SOP' | 'COMPLIANCE_RULE' | 'MARKETING_RULE';
export type KnowledgeDocumentStatus = 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';

export interface KnowledgeDocument {
  document_id: string;
  store_id: string | null;
  scope_key: string;
  doc_type: KnowledgeDocType;
  title: string;
  version: string;
  status: KnowledgeDocumentStatus;
  effective_from?: string | null;
  effective_to?: string | null;
  source?: string | null;
  checksum?: string | null;
  content: string;
  created_by?: string | null;
  created_at?: string | null;
  updated_at?: string | null;
}

export interface KnowledgeChunk {
  chunk_id: string;
  document_id: string;
  chunk_no: number;
  content: string;
  token_count?: number | null;
  embedding_id?: string | null;
  vector_status?: string | null;
}

export interface KnowledgeSearchItem {
  chunk_id: string;
  document_id: string;
  document_version: string;
  chunk_no: number;
  title: string;
  doc_type: KnowledgeDocType;
  content: string;
  score: number;
  rerank_score?: number;
  source?: string | null;
  scope_override?: boolean;
  overrides_document_id?: string | null;
  conflict?: boolean;
  conflict_with?: string[];
}

export interface KnowledgeDocumentCreateInput {
  store_id?: string | null;
  doc_type: KnowledgeDocType;
  title: string;
  version: string;
  content: string;
  effective_from?: string | null;
  effective_to?: string | null;
  source?: string | null;
}

export interface KnowledgeDocumentUpdateInput {
  title?: string;
  doc_type?: KnowledgeDocType;
  content?: string;
  effective_from?: string | null;
  effective_to?: string | null;
  source?: string | null;
}

export const knowledgeApi = {
  listDocuments(
    query: {
      store_id?: string;
      doc_type?: KnowledgeDocType;
      status?: KnowledgeDocumentStatus;
      page?: number;
      page_size?: number;
    } = {},
    signal?: AbortSignal,
  ): Promise<PageData<KnowledgeDocument>> {
    const params = new URLSearchParams();
    if (query.store_id) params.set('store_id', query.store_id);
    if (query.doc_type) params.set('doc_type', query.doc_type);
    if (query.status) params.set('status', query.status);
    if (query.page) params.set('page', String(query.page));
    if (query.page_size) params.set('page_size', String(query.page_size));
    const suffix = params.toString();
    return apiData<PageData<KnowledgeDocument>>(
      suffix ? `/api/agent/knowledge/documents?${suffix}` : '/api/agent/knowledge/documents',
      { signal },
    );
  },

  getDocument(documentId: string, signal?: AbortSignal): Promise<KnowledgeDocument> {
    return apiData<KnowledgeDocument>(
      `/api/agent/knowledge/documents/${encodeURIComponent(documentId)}`,
      { signal },
    );
  },

  createDocument(body: KnowledgeDocumentCreateInput): Promise<KnowledgeDocument> {
    return apiData<KnowledgeDocument>('/api/agent/knowledge/documents', {
      method: 'POST',
      body,
      idempotencyKey: newIdempotencyKey(),
    });
  },

  updateDocument(documentId: string, body: KnowledgeDocumentUpdateInput): Promise<KnowledgeDocument> {
    return apiData<KnowledgeDocument>(
      `/api/agent/knowledge/documents/${encodeURIComponent(documentId)}`,
      {
        method: 'PUT',
        body,
        idempotencyKey: newIdempotencyKey(),
      },
    );
  },

  publishDocument(documentId: string): Promise<Record<string, unknown>> {
    return apiData<Record<string, unknown>>(
      `/api/agent/knowledge/documents/${encodeURIComponent(documentId)}/publish`,
      {
        method: 'POST',
        body: {},
        idempotencyKey: newIdempotencyKey(),
      },
    );
  },

  archiveDocument(documentId: string): Promise<Record<string, unknown>> {
    return apiData<Record<string, unknown>>(
      `/api/agent/knowledge/documents/${encodeURIComponent(documentId)}/archive`,
      {
        method: 'POST',
        body: {},
        idempotencyKey: newIdempotencyKey(),
      },
    );
  },

  reindexDocument(documentId: string): Promise<Record<string, unknown>> {
    return apiData<Record<string, unknown>>(
      `/api/agent/knowledge/documents/${encodeURIComponent(documentId)}/reindex`,
      {
        method: 'POST',
        body: {},
        idempotencyKey: newIdempotencyKey(),
      },
    );
  },

  listChunks(
    documentId: string,
    signal?: AbortSignal,
  ): Promise<{ items: KnowledgeChunk[]; total: number }> {
    return apiData<{ items: KnowledgeChunk[]; total: number }>(
      `/api/agent/knowledge/documents/${encodeURIComponent(documentId)}/chunks`,
      { signal },
    );
  },

  search(body: {
    query: string;
    store_id?: string | null;
    doc_type?: KnowledgeDocType;
    top_k?: number;
  }): Promise<{ query: string; items: KnowledgeSearchItem[] }> {
    return apiData<{ query: string; items: KnowledgeSearchItem[] }>('/api/agent/knowledge/search', {
      method: 'POST',
      body,
      timeoutMs: 45000,
    });
  },
};
