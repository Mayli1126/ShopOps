import { useRef, useState } from 'react';
import { Alert, Button, Modal, Select, Space, Typography } from 'antd';
import { adsApi, type AdImportBatchWithApproval } from '@/api/ads';
import { errorMessage } from '@/api/errors';
import type { AdImportMode } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  AD_CSV_HEADER,
  AD_IMPORT_MODES,
  AD_IMPORT_MODE_HINTS,
  AD_IMPORT_MODE_LABELS,
} from '../adsUtils';

export interface AdImportUploadModalProps {
  onClose: () => void;
  onSuccess: (batch: AdImportBatchWithApproval) => void | Promise<void>;
}

const MODE_OPTIONS = AD_IMPORT_MODES.map((mode) => ({
  value: mode,
  label: AD_IMPORT_MODE_LABELS[mode],
}));

export function AdImportUploadModal({ onClose, onSuccess }: AdImportUploadModalProps) {
  const [file, setFile] = useState<File | null>(null);
  const [importMode, setImportMode] = useState<AdImportMode>('REJECT_DUPLICATE');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ file: File; mode: AdImportMode } | null>(null);

  const action = useIdempotentAction('ops:ad:import:upload', (key) => {
    if (!payloadRef.current) throw new Error('missing import upload payload');
    return adsApi.uploadImport(payloadRef.current.file, payloadRef.current.mode, key);
  });

  const submit = async () => {
    if (action.pending) return;
    if (!file) {
      setValidationError('请选择 CSV 文件');
      return;
    }
    setValidationError(null);
    payloadRef.current = { file, mode: importMode };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="上传广告 CSV"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={640}
      data-testid="ad-import-upload-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="ad-import-upload-submit"
            onClick={() => void submit()}
          >
            上传并校验
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="上传仅校验并创建批次，不应用数据；任一错误行整批拒绝，校验通过后需由运营人工应用。"
        />
        <div>
          <Typography.Text strong>固定 CSV 表头</Typography.Text>
          <pre
            data-testid="ad-import-csv-header"
            style={{
              margin: '4px 0 0',
              padding: 8,
              background: '#fafafa',
              borderRadius: 6,
              whiteSpace: 'pre-wrap',
              wordBreak: 'break-all',
            }}
          >
            {AD_CSV_HEADER}
          </pre>
          <Typography.Text type="secondary">
            非负整数、clicks≤impressions、活动须归属当前店铺；UTF-8 编码。
          </Typography.Text>
        </div>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="ad-import-upload-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="上传广告 CSV 失败"
            description={errorMessage(action.error)}
            data-testid="ad-import-upload-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>CSV 文件（必填）</Typography.Text>
          <input
            aria-label="CSV 文件"
            data-testid="ad-import-file"
            type="file"
            accept=".csv,text/csv"
            disabled={action.pending}
            onChange={(event) => setFile(event.target.files?.[0] ?? null)}
            style={{ display: 'block', marginTop: 6 }}
          />
          {file ? (
            <Typography.Text type="secondary" data-testid="ad-import-file-name">
              已选择：{file.name}
            </Typography.Text>
          ) : null}
        </div>
        <div>
          <Typography.Text strong>导入模式（必填）</Typography.Text>
          <Select
            aria-label="导入模式"
            data-testid="ad-import-mode"
            value={importMode}
            options={MODE_OPTIONS}
            disabled={action.pending}
            onChange={(value: AdImportMode) => setImportMode(value)}
            style={{ width: '100%', marginTop: 4 }}
          />
          <Typography.Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
            {AD_IMPORT_MODE_HINTS[importMode]}
          </Typography.Text>
        </div>
      </Space>
    </Modal>
  );
}
