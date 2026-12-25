import { useRef } from 'react';
import { Button } from 'antd';
import { refundsApi } from '@/api/refunds';
import type { ReturnOrder } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

export interface ReturnReceivedButtonProps {
  refundId: string;
  onSuccess: (returnOrder: ReturnOrder) => void | Promise<void>;
  onError?: (error: unknown) => void;
}

export function ReturnReceivedButton({
  refundId,
  onSuccess,
  onError,
}: ReturnReceivedButtonProps) {
  const caughtRef = useRef<unknown>(null);
  const action = useIdempotentAction(`ops:refund:return-received:${refundId}`, async (key) => {
    try {
      return await refundsApi.receiveOpsReturn(refundId, key);
    } catch (caught) {
      caughtRef.current = caught;
      throw caught;
    }
  });

  const run = async () => {
    if (action.pending) return;
    caughtRef.current = null;
    const result = await action.run();
    if (result) {
      await onSuccess(result);
    } else if (caughtRef.current) {
      onError?.(caughtRef.current);
    }
  };

  return (
    <Button
      type="primary"
      loading={action.pending}
      disabled={action.pending}
      data-testid={`return-received-${refundId}`}
      onClick={() => void run()}
    >
      标记收到退货
    </Button>
  );
}
