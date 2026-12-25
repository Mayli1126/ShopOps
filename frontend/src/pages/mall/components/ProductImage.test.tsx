import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { ProductImage } from './ProductImage';

describe('ProductImage', () => {
  afterEach(() => cleanup());

  it('renders the original image path when available', () => {
    render(<ProductImage src="/seed/placeholders/digital_phone.svg" alt="示例手机" />);
    const img = screen.getByRole('img', { name: '示例手机' });
    expect(img).toHaveAttribute('src', '/seed/placeholders/digital_phone.svg');
  });

  it('falls back to a placeholder when the image is missing or fails to load', () => {
    const { rerender } = render(<ProductImage src={undefined} alt="无图商品" />);
    expect(screen.getByTestId('product-image-fallback')).toHaveAccessibleName('无图商品（图片占位）');

    rerender(<ProductImage src="/broken.svg" alt="坏图商品" />);
    const img = screen.getByRole('img', { name: '坏图商品' });
    fireEvent.error(img);
    expect(screen.getByTestId('product-image-fallback')).toBeInTheDocument();
    expect(screen.getByTestId('product-image-fallback')).toHaveAccessibleName('坏图商品（图片占位）');
  });
});
