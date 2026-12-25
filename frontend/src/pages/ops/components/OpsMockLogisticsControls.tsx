import { useRef } from 'react';
import { Button, Space } from 'antd';
import { opsOrdersApi } from '@/api/opsOrders';
import type { MockLogisticsEventCode, MockLogisticsEventResponse } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { mockLogisticsEventLabel } from '@/pages/consumer/logisticsUtils';

export interface OpsMockLogisticsControlsProps {
  orderId: string;
  eventCodes: MockLogisticsEventCode[];
  disabled?: boolean;
  onDone: (response: MockLogisticsEventResponse) => void | Promise<void>;
  onError: (error: unknown) => void;
}

function MockEventButton({
  orderId,
  eventCode,
  disabled,
  onDone,
  onError,
}: {
  orderId: string;
  eventCode: MockLogisticsEventCode;
  disabled: boolean;
  onDone: OpsMockLogisticsControlsProps['onDone'];
  onError: OpsMockLogisticsControlsProps['onError'];
}) {
  const caughtRef = useRef<unknown>(null);
  const action = useIdempotentAction(`ops:mock-logistics:${orderId}:${eventCode}`, async (key) => {
    try {
      return await opsOrdersApi.triggerMockLogisticsEvent(orderId, { event_code: eventCode }, key);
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
      await onDone(result);
    } else if (caughtRef.current) {
      onError(caughtRef.current);
    }
  };

  return (
    <Button
      loading={action.pending}
      disabled={disabled || action.pending}
      data-testid={`mock-logistics-${eventCode.toLowerCase()}`}
      onClick={() => void run()}
    >
      {mockLogisticsEventLabel(eventCode)}
    </Button>
  );
}

export function OpsMockLogisticsControls({
  orderId,
  eventCodes,
  disabled = false,
  onDone,
  onError,
}: OpsMockLogisticsControlsProps) {
  if (eventCodes.length === 0) return null;
  return (
    <Space wrap data-testid="mock-logistics-controls">
      {eventCodes.map((eventCode) => (
        <MockEventButton
          key={eventCode}
          orderId={orderId}
          eventCode={eventCode}
          disabled={disabled}
          onDone={onDone}
          onError={onError}
        />
      ))}
    </Space>
  );
}
