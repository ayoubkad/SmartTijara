'use client';

import { useEffect, useState } from 'react';
import Image from 'next/image';
import { Package, Pencil, Trash2 } from 'lucide-react';
import { ActionMenu } from '@/components/ui/action-menu';
import { Badge } from '@/components/ui/commerce';
import { DashboardGlyph } from '@/components/ui/dashboard-glyph';
import type { Product } from '../types';

function ProductThumbnail({ product }: { product: Product }) {
  const [failedSource, setFailedSource] = useState<string | null>(null);
  const source = product.coverImageUrl;

  return (
    <div className="commerce-product-card__thumbnail">
      {source && source !== failedSource ? (
        <Image src={source} alt={product.name} fill sizes="56px" className="object-contain" onError={() => setFailedSource(source)} />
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
  const [openProductId, setOpenProductId] = useState<string | null>(null);

  useEffect(() => {
    if (openProductId && !products.some((product) => product.id === openProductId)) {
      setOpenProductId(null);
    }
  }, [openProductId, products]);

  return (
    <ul className="commerce-product-cards" aria-label="Liste des produits">
      {products.map((product) => (
        <li key={product.id}>
          <article className="commerce-product-card" aria-label={product.name}>
            <div className="commerce-product-card__header">
              <ProductThumbnail product={product} />
              <div className="commerce-product-card__identity">
                <h2 className="commerce-product-card__name" dir="auto" title={product.name}>{product.name}</h2>
                <p className="commerce-product-card__category" dir="auto" title={product.category || 'General'}>{product.category || 'General'}</p>
              </div>
              <ActionMenu
                label={`Actions pour ${product.name}`}
                open={openProductId === product.id}
                onOpenChange={(open) => setOpenProductId(open ? product.id : null)}
                actions={[
                  { label: 'Modifier', icon: Pencil, onSelect: () => onEdit(product) },
                  { label: 'Supprimer', icon: Trash2, tone: 'danger', onSelect: () => onDelete(product.id) },
                ]}
              />
            </div>
            <p className="commerce-product-card__price">{Number(product.price || 0).toLocaleString('fr-FR')} <span>MAD</span></p>
            <div className="commerce-product-card__footer">
              <Badge tone={product.stockQuantity > 0 ? 'success' : 'danger'}>
                <DashboardGlyph name={product.stockQuantity > 0 ? 'stock-status' : 'alert'} className="h-4 w-4 shrink-0" />
                {product.stockQuantity > 0 ? 'En stock' : 'Rupture'}
              </Badge>
              {product.stockQuantity != null && (
                <span className="commerce-product-card__quantity">{product.stockQuantity} unités</span>
              )}
            </div>
          </article>
        </li>
      ))}
    </ul>
  );
}
