'use client';

import { useI18n } from '@/lib/i18n';
import { useEffect, useState } from 'react';
import Image from 'next/image';
import { Package, Pencil, Trash2 } from 'lucide-react';
import { ActionMenu } from '@/components/ui/action-menu';
import { Badge } from '@/components/ui/commerce';
import { DashboardGlyph } from '@/components/ui/dashboard-glyph';
import { cloudinaryContainThumbLoader, toCloudinaryImageUrl } from '@/lib/cloudinaryUrl';
import type { Product } from '../types';
import { productCategoryLabel } from '../utils';

function ProductThumbnail({ product }: { product: Product }) {
  const [failedSource, setFailedSource] = useState<string | null>(null);
  const source = product.coverImageUrl;

  return (
    <div className="commerce-product-card__thumbnail">
      {source && source !== failedSource ? (
        <Image
          src={toCloudinaryImageUrl(source, { width: 160 })}
          loader={cloudinaryContainThumbLoader}
          alt={product.name}
          fill
          sizes="56px"
          className="object-contain"
          onError={() => setFailedSource(source)}
        />
      ) : (
        <Package className="h-6 w-6" aria-hidden="true" />
      )}
    </div>
  );
}

export function ProductMobileCards({ products, onEdit, onDelete }: {
  products: Product[];
  onEdit: (product: Product) => void;
  onDelete: (productId: string) => void;
}) {
  const { t, formatNumber, formatCurrency } = useI18n();
  const [openProductId, setOpenProductId] = useState<string | null>(null);

  useEffect(() => {
    if (openProductId && !products.some((product) => product.id === openProductId)) {
      setOpenProductId(null);
    }
  }, [openProductId, products]);

  return (
    <ul className="commerce-product-cards" aria-label={t('products.list.label')}>
      {products.map((product) => (
        <li key={product.id}>
          <article className="commerce-product-card" aria-label={product.name}>
            <div className="commerce-product-card__header">
              <ProductThumbnail product={product} />
              <div className="commerce-product-card__identity">
                <h2 className="commerce-product-card__name" dir="auto" title={product.name}>{product.name}</h2>
                <p className="commerce-product-card__category" dir="auto" title={productCategoryLabel(product.category, t)}>{productCategoryLabel(product.category, t)}</p>
              </div>
              <ActionMenu
                label={t('products.actions.forProduct', { name: product.name })}
                open={openProductId === product.id}
                onOpenChange={(open) => setOpenProductId(open ? product.id : null)}
                actions={[
                  { label: t('products.actions.edit'), icon: Pencil, onSelect: () => onEdit(product) },
                  { label: t('products.actions.delete'), icon: Trash2, tone: 'danger', onSelect: () => onDelete(product.id) },
                ]}
              />
            </div>
            <p className="commerce-product-card__price">{formatCurrency(product.price || 0)}</p>
            <div className="commerce-product-card__footer">
              <Badge tone={(product.stockQuantity ?? 0) > 0 ? ((product.stockQuantity ?? 0) <= 5 ? 'warning' : 'success') : 'danger'}>
                <DashboardGlyph name={(product.stockQuantity ?? 0) > 5 ? 'stock-status' : 'alert'} className="h-4 w-4 shrink-0" />
                {(product.stockQuantity ?? 0) === 0
                  ? t('products.stock.shortOut')
                  : (product.stockQuantity ?? 0) <= 5
                    ? t('products.stock.low')
                    : t('products.stock.available')}
              </Badge>
              {product.stockQuantity != null && (
                <span className="commerce-product-card__quantity">{t('products.quantity', { count: formatNumber(product.stockQuantity) })}</span>
              )}
            </div>
          </article>
        </li>
      ))}
    </ul>
  );
}
