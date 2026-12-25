import { Typography } from 'antd';
import { formatPriceCents } from '../catalogUtils';

export interface ProductPriceProps {
  cents?: number | null;
  suffix?: string;
  strong?: boolean;
}

export function ProductPrice({ cents, suffix, strong = true }: ProductPriceProps) {
  const text = formatPriceCents(cents);
  return (
    <Typography.Text
      type={text === '暂无价格' ? 'secondary' : undefined}
      strong={strong && text !== '暂无价格'}
      data-testid="product-price"
      style={{ color: text === '暂无价格' ? undefined : '#cf1322', fontSize: 18 }}
    >
      {text}
      {suffix && text !== '暂无价格' ? suffix : null}
    </Typography.Text>
  );
}
