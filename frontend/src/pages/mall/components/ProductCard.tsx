import { Link } from 'react-router-dom';
import type { MallProduct } from '@/api/types';
import { ProductImage } from './ProductImage';
import { ProductPrice } from './ProductPrice';

export interface ProductCardProps {
  product: MallProduct;
  storeName?: string;
}

export function ProductCard({ product, storeName }: ProductCardProps) {
  return (
    <article
      className="shopops-product-card"
      data-testid={`product-card-${product.id}`}
    >
      <Link
        to={`/products/${product.id}`}
        aria-label={`查看商品 ${product.title}`}
        className="shopops-product-media"
      >
        <ProductImage
          src={product.images_json?.[0] ?? undefined}
          alt={product.title}
        />
      </Link>
      <div className="shopops-product-body">
        {product.brand ? (
          <div className="shopops-product-brand">{product.brand}</div>
        ) : null}
        <Link to={`/products/${product.id}`} className="shopops-product-title" title={product.title}>
          {product.title}
        </Link>
        <div className="shopops-product-meta-row">
          <ProductPrice cents={product.min_price_cents} suffix=" 起" />
          {storeName ? (
            <span className="shopops-product-store" title={storeName}>
              {storeName}
            </span>
          ) : null}
        </div>
      </div>
    </article>
  );
}
