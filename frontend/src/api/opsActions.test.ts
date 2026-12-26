import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { opsActionsApi } from './opsActions';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 202): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

describe('ops actions API (T11/D25)', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    clearAccessToken();
    clearRequestStoreId();
    setAccessToken('ops-token');
    setRequestStoreId('store-1');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearAccessToken();
    clearRequestStoreId();
  });

  it('creates action proposal with store scope, explicit idempotency key and params', async () => {
    fetchMock.mockResolvedValueOnce(
      ok({ approval_id: 'approval-1', status: 'PENDING', approval_mode: 'APPROVAL' }),
    );
    const body = {
      action_type: 'PUBLISH_PRODUCT',
      approval_mode: 'APPROVAL' as const,
      params: { product_id: 'product-1' },
      summary: '提交发布审批',
      evidence: { version_no: 1 },
    };
    const result = await opsActionsApi.createProposal(body, 'idem-action-1');
    expect(result.approval_id).toBe('approval-1');
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/actions');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual(body);
    const headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-action-1');
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer ops-token');
  });
});
