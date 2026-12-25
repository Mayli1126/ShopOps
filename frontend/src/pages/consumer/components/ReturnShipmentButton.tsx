import { useState } from 'react';
import { Button } from 'antd';
import type { ReturnOrder } from '@/api/types';
import { ReturnShipmentModal } from './ReturnShipmentModal';

export interface ReturnShipmentButtonProps {
  refundId: string;
  onSubmitted: (returnOrder: ReturnOrder) => void | Promise<void>;
}

export function ReturnShipmentButton({ refundId, onSubmitted }: ReturnShipmentButtonProps) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <Button
        size="small"
        type="primary"
        data-testid={`submit-return-shipment-${refundId}`}
        onClick={() => setOpen(true)}
      >
        填写退货物流
      </Button>
      {open ? (
        <ReturnShipmentModal
          refundId={refundId}
          onClose={() => setOpen(false)}
          onSuccess={async (returnOrder) => {
            setOpen(false);
            await onSubmitted(returnOrder);
          }}
        />
      ) : null}
    </>
  );
}
