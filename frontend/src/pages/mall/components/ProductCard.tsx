import { Card, Space, Tag, Typography } from 'antd';
import { Link } from 'react-router-dom';
import type { MallProduct } from '@/api/types';
import { ProductImage } from './ProductImage';
import { ProductPrice } from './ProductPrice';

export interface ProductCardProps {
  product: MallProduct;
}

export function ProductCard({ product }: ProductCardProps) {
  return (
    <Card
      hoverable
      size="small"
      data-testid={`product-card-${product.id}`}
      cover={
        <Link to={`/products/${product.id}`} aria-label={`查看商品 ${product.title}`}>
          <ProductImage
            src={product.images_json?.[0] ?? undefined}
            alt={product.title}
          />
        </Link>
      }
    >
      <Space direction="vertical" size="small" style={{ width: '100%' }}>
        {product.brand ? <Tag color="blue">{product.brand}</Tag> : null}
        <Link
          to={`/products/${product.id}`}
          style={{ color: 'inherit', fontWeight: 600 }}
        >
          <Typography.Text strong ellipsis={{ tooltip: product.title }}>
            {product.title}
          </Typography.Text>
        </Link>
        <ProductPrice cents={product.min_price_cents} suffix=" 起" />
      </Space>
    </Card>
  );
}
