import { useEffect, useState, type CSSProperties } from 'react';
import { PictureOutlined } from '@ant-design/icons';

export interface ProductImageProps {
  src?: string | null;
  alt: string;
  style?: CSSProperties;
  className?: string;
}

const baseStyle: CSSProperties = {
  width: '100%',
  aspectRatio: '4 / 3',
  objectFit: 'cover',
  display: 'block',
  background: '#f5f5f5',
};

export function ProductImage({ src, alt, style, className }: ProductImageProps) {
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    setFailed(false);
  }, [src]);

  if (!src || failed) {
    return (
      <div
        className={className}
        role="img"
        aria-label={`${alt}（图片占位）`}
        data-testid="product-image-fallback"
        style={{
          ...baseStyle,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          color: '#bfbfbf',
          fontSize: 30,
          ...style,
        }}
      >
        <PictureOutlined aria-hidden />
      </div>
    );
  }

  const isSeedPlaceholder = Boolean(src && src.startsWith('/seed/placeholders/'));

  return (
    <img
      className={className}
      src={src}
      alt={alt}
      loading="lazy"
      onError={() => setFailed(true)}
      style={{
        ...baseStyle,
        ...(isSeedPlaceholder
          ? { filter: 'grayscale(1) contrast(0.95) brightness(1.04)' }
          : null),
        ...style,
      }}
    />
  );
}
