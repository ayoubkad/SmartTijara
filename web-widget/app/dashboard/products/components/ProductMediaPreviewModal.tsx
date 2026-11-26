'use client';

import React, { useEffect, useId, useState } from 'react';
import { useI18n } from '@/lib/i18n';
import { toCloudinaryImageUrl, toCloudinaryVideoPosterUrl } from '@/lib/cloudinaryUrl';
import type { Product, ProductMediaItem } from '../types';

function PreviewImagesStage({
  images,
  index,
  onSelectIndex,
}: {
  images: ProductMediaItem[];
  index: number;
  onSelectIndex: React.Dispatch<React.SetStateAction<number>>;
}) {
  const { t } = useI18n();
  const current = images[index];
  return (
    <>
      {current && (
        // eslint-disable-next-line @next/next/no-img-element
        <img
          src={toCloudinaryImageUrl(current.deliveryUrl || current.url, { width: 1080 })}
          alt={t('products.media.preview')}
          className="mt-3 max-h-80 w-full rounded-lg object-contain"
        />
      )}
      {images.length > 1 && (
        <div className="mt-3 flex justify-between">
          <button type="button" onClick={() => onSelectIndex((value) => (value - 1 + images.length) % images.length)}>
            {t('customers.media.previous')}
          </button>
          <button type="button" onClick={() => onSelectIndex((value) => (value + 1) % images.length)}>
            {t('customers.media.next')}
          </button>
        </div>
      )}
    </>
  );
}

function PreviewVideoStage({ video }: { video: ProductMediaItem }) {
  const posterSource = video.thumbnailUrl || video.deliveryUrl || video.url;
  return (
    <video
      controls
      playsInline
      preload="metadata"
      poster={toCloudinaryVideoPosterUrl(posterSource, 640)}
      src={video.deliveryUrl || video.url}
      className="mt-3 w-full rounded-lg"
    />
  );
}

export function ProductMediaPreviewModal({ product, onClose }: { product: Product | null; onClose: () => void }) {
  const { t } = useI18n();
  const titleId = useId();
  const [index, setIndex] = useState(0);
  useEffect(() => { setIndex(0); }, [product?.id]);
  if (!product) return null;

  return (
    <div className="fixed inset-0 z-[120] flex items-center justify-center p-4" role="dialog" aria-modal="true" aria-labelledby={titleId}>
      <button type="button" className="absolute inset-0 bg-black/50" aria-label={t('products.media.closePreview')} onClick={onClose} />
      <div className="relative z-10 w-full max-w-lg rounded-2xl bg-background p-4">
        <h2 id={titleId} className="text-lg font-semibold">{product.name}</h2>
        <PreviewImagesStage images={product.images ?? []} index={index} onSelectIndex={setIndex} />
        {product.video && <PreviewVideoStage video={product.video} />}
      </div>
    </div>
  );
}
