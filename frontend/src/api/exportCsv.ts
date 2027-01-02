import { resolveRequestUrl } from './client';
import { ApiError } from './errors';
import { getRequestStoreId } from '@/auth/storeContext';
import { getAccessToken } from '@/auth/tokenMemory';

export async function downloadAuthenticatedCsv(path: string, fallbackFilename: string): Promise<void> {
  const headers: Record<string, string> = { Accept: 'text/csv' };
  const token = getAccessToken();
  if (token) headers.Authorization = `Bearer ${token}`;
  const storeId = getRequestStoreId();
  if (storeId) headers['X-Store-Id'] = storeId;

  const response = await fetch(resolveRequestUrl(path), {
    method: 'GET',
    headers,
    credentials: 'include',
  });
  if (!response.ok) {
    throw new ApiError({
      code: 'INTERNAL_ERROR',
      userMessage: `导出失败（HTTP ${response.status}）`,
      httpStatus: response.status,
      source: 'http',
      retryable: false,
      traceId: '',
    });
  }

  const blob = await response.blob();
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = fallbackFilename;
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  URL.revokeObjectURL(url);
}
