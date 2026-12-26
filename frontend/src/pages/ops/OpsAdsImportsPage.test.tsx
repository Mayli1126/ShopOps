import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { AdImportBatchWithApproval } from '@/api/ads';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsAdsImportsPage } from './OpsAdsImportsPage';

vi.mock('@/api/ads', () => ({
  adsApi: {
    listImports: vi.fn(),
    uploadImport: vi.fn(),
    getImport: vi.fn(),
    applyImport: vi.fn(),
    rejectImport: vi.fn(),
  },
}));

import { adsApi } from '@/api/ads';

const adsMock = vi.mocked(adsApi);

const readyBatch: AdImportBatchWithApproval = {
  id: 'batch-ready',
  store_id: 'store-1',
  file_name: 'ads.csv',
  file_sha256: 'a'.repeat(64),
  import_mode: 'OVERWRITE',
  status: 'READY',
  total_rows: 3,
  applied_rows: 0,
  skipped_rows: 0,
  error_rows: 0,
  errors: [],
  created_at: '2026-12-26T10:00:00',
  finished_at: null,
};

const confirmBatch: AdImportBatchWithApproval = {
  ...readyBatch,
  id: 'batch-confirm',
  status: 'CONFIRM_PENDING',
  approval_id: 'approval-import-1',
};

const rejectedBatch: AdImportBatchWithApproval = {
  ...readyBatch,
  id: 'batch-rejected',
  status: 'REJECTED',
  error_rows: 1,
  errors: [{ row_no: 2, error_code: 'NEGATIVE_VALUE', message: 'impressions 不能为负' }],
};

const appliedBatch: AdImportBatchWithApproval = {
  ...readyBatch,
  status: 'APPLIED',
  applied_rows: 3,
  finished_at: '2026-12-26T10:05:00',
};

function setActor(role: StoreRole | null, platformRole = 'NONE') {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: 'u-1', username: 'operator', platform_role: platformRole },
    stores: role ? [{ storeId: 'store-1', name: '演示店铺', role }] : [],
    selectedStoreId: role ? 'store-1' : null,
    storeEpoch: 0,
  });
}

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderPage(entry = '/ops/ads/imports') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/ads/imports"
          element={
            <>
              <OpsAdsImportsPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsAdsImportsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    adsMock.listImports.mockResolvedValue({
      items: [readyBatch, confirmBatch, rejectedBatch],
      total: 3,
      page: 1,
      page_size: 20,
    });
    adsMock.getImport.mockResolvedValue(rejectedBatch);
    adsMock.uploadImport.mockResolvedValue({ ...readyBatch, id: 'batch-uploaded' });
    adsMock.applyImport.mockResolvedValue(appliedBatch);
    adsMock.rejectImport.mockResolvedValue({ ...readyBatch, status: 'REJECTED' });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders batches, URL query, approval link, detail errors and role restrictions', async () => {
    renderPage('/ops/ads/imports?status=READY&page=2&sort=created_at');
    expect(await screen.findByTestId('ad-import-card-batch-ready')).toBeInTheDocument();
    expect(adsMock.listImports).toHaveBeenCalledWith(
      { status: 'READY', page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=READY&page=2&sort=created_at',
    );
    const ready = screen.getByTestId('ad-import-card-batch-ready');
    expect(ready).toHaveTextContent('待应用');
    expect(ready).toHaveTextContent('覆盖已有数据');
    expect(ready).toHaveTextContent('总行数：3');
    expect(screen.getByTestId('apply-import-batch-ready')).toBeInTheDocument();
    expect(screen.getByTestId('reject-import-batch-ready')).toBeInTheDocument();
    expect(screen.getByTestId('import-approval-link-batch-confirm')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-import-1',
    );
    expect(screen.getByTestId('reject-import-batch-confirm')).toBeInTheDocument();
    expect(screen.queryByTestId('apply-import-batch-confirm')).not.toBeInTheDocument();
    expect(screen.queryByTestId('apply-import-batch-rejected')).not.toBeInTheDocument();
    expect(screen.queryByTestId('reject-import-batch-rejected')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('view-import-batch-rejected'));
    expect(await screen.findByTestId('ad-import-detail-drawer')).toBeInTheDocument();
    expect(adsMock.getImport).toHaveBeenCalledWith('batch-rejected', expect.anything());
    expect(await screen.findByTestId('ad-import-detail-errors')).toHaveTextContent(
      'impressions 不能为负',
    );
    expect(screen.getByTestId('ad-import-detail-errors')).toHaveTextContent('NEGATIVE_VALUE');
    cleanup();

    setActor('CS');
    renderPage();
    await screen.findByTestId('ad-import-card-batch-ready');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('open-ad-import-upload')).not.toBeInTheDocument();
    expect(screen.queryByTestId('apply-import-batch-ready')).not.toBeInTheDocument();
    expect(screen.queryByTestId('reject-import-batch-ready')).not.toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    adsMock.listImports.mockClear();
    renderPage();
    expect(await screen.findByText('平台管理员不进入广告管理')).toBeInTheDocument();
    expect(adsMock.listImports).not.toHaveBeenCalled();
  });

  it('validates upload, sends multipart args with key retry and refreshes list', async () => {
    adsMock.uploadImport
      .mockRejectedValueOnce(new ApiError({ code: 'VALIDATION_ERROR', httpStatus: 400 }))
      .mockResolvedValueOnce({ ...readyBatch, id: 'batch-uploaded' });
    renderPage();
    await screen.findByTestId('ad-import-card-batch-ready');
    fireEvent.click(screen.getByTestId('open-ad-import-upload'));
    expect(await screen.findByTestId('ad-import-upload-modal')).toBeInTheDocument();
    expect(screen.getByTestId('ad-import-csv-header')).toHaveTextContent(
      'campaign_id,stat_date,impressions,clicks,spend_cents,conversions,revenue_cents',
    );
    fireEvent.click(screen.getByTestId('ad-import-upload-submit'));
    expect(await screen.findByTestId('ad-import-upload-validation-error')).toHaveTextContent(
      '请选择 CSV 文件',
    );
    expect(adsMock.uploadImport).not.toHaveBeenCalled();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '导入模式' }));
    fireEvent.click(await screen.findByText('仅追加新行'));
    const file = new File(['campaign_id,stat_date\n'], 'ads.csv', { type: 'text/csv' });
    fireEvent.change(screen.getByTestId('ad-import-file'), { target: { files: [file] } });
    expect(screen.getByTestId('ad-import-file-name')).toHaveTextContent('ads.csv');
    fireEvent.click(screen.getByTestId('ad-import-upload-submit'));
    fireEvent.click(screen.getByTestId('ad-import-upload-submit'));
    await waitFor(() => expect(adsMock.uploadImport).toHaveBeenCalledTimes(1));
    const [calledFile, calledMode, key] = adsMock.uploadImport.mock.calls[0];
    expect(calledFile.name).toBe('ads.csv');
    expect(calledMode).toBe('APPEND_NEW_ONLY');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    expect(await screen.findByTestId('ad-import-upload-error')).toHaveTextContent('请求参数');
    expect(adsMock.listImports).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('ad-import-upload-submit'));
    await waitFor(() => expect(adsMock.uploadImport).toHaveBeenCalledTimes(2));
    expect(adsMock.uploadImport.mock.calls[1][2]).toBe(key);
    await waitFor(() => expect(adsMock.listImports).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('ad-imports-notice')).toHaveTextContent('导入批次已创建');
    expect(screen.queryByTestId('ad-import-upload-modal')).not.toBeInTheDocument();
  });

  it('applies READY batch with explicit key retry and refreshes status', async () => {
    adsMock.listImports
      .mockResolvedValueOnce({ items: [readyBatch], total: 1, page: 1, page_size: 20 })
      .mockResolvedValueOnce({ items: [appliedBatch], total: 1, page: 1, page_size: 20 });
    adsMock.applyImport
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce(appliedBatch);
    renderPage();
    await screen.findByTestId('apply-import-batch-ready');
    fireEvent.click(screen.getByTestId('apply-import-batch-ready'));
    fireEvent.click(screen.getByTestId('apply-import-batch-ready'));
    await waitFor(() => expect(adsMock.applyImport).toHaveBeenCalledTimes(1));
    const [batchId, key] = adsMock.applyImport.mock.calls[0];
    expect(batchId).toBe('batch-ready');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    expect(await screen.findByTestId('import-apply-error-batch-ready')).toHaveTextContent(
      '当前业务状态',
    );
    expect(adsMock.listImports).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('apply-import-batch-ready'));
    await waitFor(() => expect(adsMock.applyImport).toHaveBeenCalledTimes(2));
    expect(adsMock.applyImport.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(adsMock.listImports).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('import-status-batch-ready')).toHaveTextContent('已应用'),
    );
    expect(screen.getByTestId('ad-imports-notice')).toHaveTextContent('批次已应用');
    expect(screen.queryByTestId('apply-import-batch-ready')).not.toBeInTheDocument();
  });

  it('validates and rejects batch reason with key retry and refresh', async () => {
    adsMock.listImports
      .mockResolvedValueOnce({ items: [readyBatch], total: 1, page: 1, page_size: 20 })
      .mockResolvedValueOnce({
        items: [{ ...readyBatch, status: 'REJECTED' }],
        total: 1,
        page: 1,
        page_size: 20,
      });
    adsMock.rejectImport
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ ...readyBatch, status: 'REJECTED' });
    renderPage();
    await screen.findByTestId('reject-import-batch-ready');
    fireEvent.click(screen.getByTestId('reject-import-batch-ready'));
    expect(await screen.findByTestId('ad-import-reject-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('ad-import-reject-submit'));
    expect(await screen.findByTestId('ad-import-reject-validation-error')).toHaveTextContent(
      '请填写拒绝原因',
    );
    fireEvent.change(screen.getByTestId('ad-import-reject-reason'), {
      target: { value: 'x'.repeat(513) },
    });
    fireEvent.click(screen.getByTestId('ad-import-reject-submit'));
    expect(await screen.findByTestId('ad-import-reject-validation-error')).toHaveTextContent(
      '不能超过 512 个字符',
    );
    expect(adsMock.rejectImport).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('ad-import-reject-reason'), {
      target: { value: '  数据有误  ' },
    });
    fireEvent.click(screen.getByTestId('ad-import-reject-submit'));
    fireEvent.click(screen.getByTestId('ad-import-reject-submit'));
    await waitFor(() => expect(adsMock.rejectImport).toHaveBeenCalledTimes(1));
    const [batchId, body, key] = adsMock.rejectImport.mock.calls[0];
    expect(batchId).toBe('batch-ready');
    expect(body).toEqual({ reason: '数据有误' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('ad-import-reject-error')).toHaveTextContent('当前业务状态');
    expect(adsMock.listImports).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('ad-import-reject-submit'));
    await waitFor(() => expect(adsMock.rejectImport).toHaveBeenCalledTimes(2));
    expect(adsMock.rejectImport.mock.calls[1][2]).toBe(key);
    await waitFor(() => expect(adsMock.listImports).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('import-status-batch-ready')).toHaveTextContent('已拒绝'),
    );
    expect(screen.getByTestId('ad-imports-notice')).toHaveTextContent('导入批次已拒绝');
    expect(screen.queryByTestId('ad-import-reject-modal')).not.toBeInTheDocument();
  });

  it('shows empty, forbidden and recoverable error states', async () => {
    adsMock.listImports.mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 20 });
    const first = renderPage();
    expect(await screen.findByText('暂无导入批次')).toBeInTheDocument();
    first.unmount();

    adsMock.listImports.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    renderPage();
    expect(await screen.findByText('无权查看广告导入批次')).toBeInTheDocument();
    cleanup();

    adsMock.listImports
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [readyBatch], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('广告导入批次加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('ad-import-card-batch-ready')).toBeInTheDocument();
  });
});
