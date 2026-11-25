'use client';

import React, { forwardRef, useEffect, useImperativeHandle, useRef, useState } from 'react';
import { ChevronLeft, ChevronRight, Film, ImagePlus, X } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import { toCloudinaryImageUrl, toCloudinaryVideoPosterUrl } from '@/lib/cloudinaryUrl';
import type { Product } from '../types';
import {
  DraftMediaImage,
  DraftMediaVideo,
  mediaFileIssue,
  MediaSnapshot,
  moveItem,
  readVideoDuration,
  revokeLocalPreview,
  videoDurationDecision,
  withSingleCover,
} from '../productMedia';

export type ProductMediaHandle = {
  snapshot: () => MediaSnapshot | null;
  setProgress: (key: string, value: number | null) => void;
};

function fromProduct(product: Product | null): { images: DraftMediaImage[]; video: DraftMediaVideo | null } {
  const images = (product?.images ?? []).filter((item) => item.mediaType === 'image').map((item) => ({
    key: item.id,
    publicId: item.publicId,
    previewUrl: toCloudinaryImageUrl(item.thumbnailUrl || item.deliveryUrl || item.url, { width: 256 }),
    isCover: item.isCover,
    progress: null,
  }));
  const source = product?.video;
  const video = source ? {
    key: source.id,
    publicId: source.publicId,
    previewUrl: source.deliveryUrl || source.url,
    posterUrl: toCloudinaryVideoPosterUrl(source.thumbnailUrl || source.deliveryUrl || source.url, 480),
    durationSeconds: source.durationSeconds ?? 0,
    progress: null,
  } : null;
  return { images, video };
}

function formatDuration(seconds: number) {
  const total = Math.max(0, Math.round(seconds));
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, '0')}`;
}

function draftKey(file: File) {
  return `${file.name}-${file.size}-${file.lastModified}-${Math.random().toString(36).slice(2, 8)}`;
}

export const ProductMediaManager = forwardRef<ProductMediaHandle, { product: Product | null }>(function ProductMediaManager({ product }, ref) {
  const { t } = useI18n();
  const initial = fromProduct(product);
  const [images, setImages] = useState<DraftMediaImage[]>(initial.images);
  const [video, setVideo] = useState<DraftMediaVideo | null>(initial.video);
  const [error, setError] = useState<string | null>(null);
  const dirty = useRef(false);
  const imagesRef = useRef(images);
  const videoRef = useRef(video);
  imagesRef.current = images;
  videoRef.current = video;

  useEffect(() => () => {
    imagesRef.current.forEach((item) => revokeLocalPreview(item));
    revokeLocalPreview(videoRef.current);
  }, []);

  const publish = (nextImages: DraftMediaImage[], nextVideo: DraftMediaVideo | null) => {
    dirty.current = true;
    setImages(nextImages);
    setVideo(nextVideo);
  };

  useImperativeHandle(ref, () => ({
    snapshot: () => (dirty.current ? { images, video } : null),
    setProgress: (key, value) => {
      setImages((current) => current.map((item) => item.key === key ? { ...item, progress: value } : item));
      setVideo((current) => current && current.key === key ? { ...current, progress: value } : current);
    },
  }), [images, video]);

  const addImages = (files: FileList | null) => {
    const file = files?.[0];
    if (!file) return;
    if (images.length >= 3) {
      setError('products.media.limitImages');
      return;
    }
    const issue = mediaFileIssue(file, 'image');
    if (issue) {
      setError(issue);
      return;
    }
    setError(null);
    const next = [...images, {
      key: draftKey(file),
      file,
      previewUrl: URL.createObjectURL(file),
      isCover: images.every((item) => !item.isCover),
      progress: null,
    }];
    publish(next.some((item) => item.isCover) ? next : withSingleCover(next, 0), video);
  };

  const replaceImage = (index: number, files: FileList | null) => {
    const file = files?.[0];
    if (!file) return;
    const issue = mediaFileIssue(file, 'image');
    if (issue) {
      setError(issue);
      return;
    }
    setError(null);
    const current = images[index];
    revokeLocalPreview(current);
    const next = images.slice();
    next[index] = { ...current, key: draftKey(file), file, publicId: undefined, previewUrl: URL.createObjectURL(file), progress: null };
    publish(next, video);
  };

  const removeImage = (index: number) => {
    revokeLocalPreview(images[index]);
    const next = images.filter((_, itemIndex) => itemIndex !== index);
    publish(next.length && !next.some((item) => item.isCover) ? withSingleCover(next, 0) : next, video);
  };

  const addVideo = async (files: FileList | null) => {
    const file = files?.[0];
    if (!file) return;
    const issue = mediaFileIssue(file, 'video');
    if (issue) {
      setError(issue);
      return;
    }
    setError(null);
    try {
      const duration = await readVideoDuration(file);
      if (videoDurationDecision(duration) !== 'ok') {
        setError(videoDurationDecision(duration) === 'too_long' ? 'products.media.videoTooLong' : 'products.media.videoUnreadable');
        return;
      }
      revokeLocalPreview(video);
      publish(images, {
        key: draftKey(file),
        file,
        previewUrl: URL.createObjectURL(file),
        durationSeconds: duration,
        progress: null,
      });
    } catch {
      setError('products.media.videoUnreadable');
    }
  };

  return (
    <div className="product-media">
      <section className="product-media__section" aria-labelledby="product-media-images">
        <div className="product-media__heading">
          <h3 id="product-media-images" className="product-media__title">{t('products.media.images')}</h3>
          <span className="product-media__count" dir="ltr">{t('products.media.slotCount', { current: images.length, max: 3 })}</span>
        </div>
        {images.length > 0 && (
          <div className="product-media__grid">
            {images.map((image, index) => (
              <article key={image.key} className="product-media__card">
                <div className="product-media__frame">
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src={image.previewUrl} alt={t('products.media.preview')} />
                  {image.isCover && <span className="product-media__badge">{t('products.media.cover')}</span>}
                  <button type="button" className="product-media__icon" aria-label={t('products.media.remove')} onClick={() => removeImage(index)}>
                    <X className="h-3.5 w-3.5" aria-hidden="true" />
                  </button>
                  {image.progress != null && (
                    <div className="product-media__progress">
                      <progress value={image.progress} max={1} aria-label={t('products.media.uploading')} />
                    </div>
                  )}
                </div>
                <div className="product-media__actions">
                  <button type="button" className="product-media__step" aria-label={t('products.media.moveEarlier')} disabled={index === 0} onClick={() => publish(moveItem(images, index, index - 1), video)}>
                    <ChevronLeft className="h-3.5 w-3.5" aria-hidden="true" />
                  </button>
                  <button type="button" className="product-media__step" aria-label={t('products.media.moveLater')} disabled={index === images.length - 1} onClick={() => publish(moveItem(images, index, index + 1), video)}>
                    <ChevronRight className="h-3.5 w-3.5" aria-hidden="true" />
                  </button>
                  {!image.isCover && (
                    <button type="button" className="product-media__setCover" onClick={() => publish(withSingleCover(images, index), video)}>{t('products.media.setCover')}</button>
                  )}
                  <label className="product-media__replace">
                    {t('products.media.replace')}
                    <input className="product-media__file" type="file" accept="image/jpeg,image/png,image/webp" onChange={(event) => { replaceImage(index, event.target.files); event.target.value = ''; }} />
                  </label>
                </div>
              </article>
            ))}
          </div>
        )}
        {images.length < 3 && (
          <label className="product-media__dropzone">
            <ImagePlus className="h-5 w-5" aria-hidden="true" />
            <span className="product-media__dropzoneTitle">{t('products.media.addImage')}</span>
            <span className="product-media__dropzoneHint">{t('products.media.imageHint')}</span>
            <input className="product-media__file" type="file" accept="image/jpeg,image/png,image/webp" onChange={(event) => { addImages(event.target.files); event.target.value = ''; }} />
          </label>
        )}
      </section>
      <section className="product-media__section" aria-labelledby="product-media-video">
        <div className="product-media__heading">
          <h3 id="product-media-video" className="product-media__title">{t('products.media.video')}</h3>
          <span className="product-media__meta">
            <span className="product-media__count" dir="ltr">{t('products.media.slotCount', { current: video ? 1 : 0, max: 1 })}</span>
            <span className="product-media__cap" dir="ltr">{t('products.media.videoCap')}</span>
          </span>
        </div>
        {video ? (
          <div className="product-media__videoCard">
            <div className="product-media__videoFrame">
              <video className="product-media__video" controls playsInline preload="metadata" poster={video.posterUrl} src={video.previewUrl} />
              <span className="product-media__duration">{formatDuration(video.durationSeconds)}</span>
              {video.progress != null && (
                <div className="product-media__progress">
                  <progress value={video.progress} max={1} aria-label={t('products.media.uploading')} />
                </div>
              )}
            </div>
            <div className="product-media__videoActions">
              <label className="product-media__replace">
                {t('products.media.replace')}
                <input className="product-media__file" type="file" accept="video/mp4,video/quicktime,video/webm" onChange={(event) => { void addVideo(event.target.files); event.target.value = ''; }} />
              </label>
              <button type="button" onClick={() => { revokeLocalPreview(video); publish(images, null); }}>{t('products.media.remove')}</button>
            </div>
          </div>
        ) : (
          <label className="product-media__dropzone">
            <Film className="h-5 w-5" aria-hidden="true" />
            <span className="product-media__dropzoneTitle">{t('products.media.addVideo')}</span>
            <span className="product-media__dropzoneHint">{t('products.media.videoHint')}</span>
            <input className="product-media__file" type="file" accept="video/mp4,video/quicktime,video/webm" onChange={(event) => { void addVideo(event.target.files); event.target.value = ''; }} />
          </label>
        )}
      </section>
      {error && <p role="status" className="product-media__error">{t(error)}</p>}
    </div>
  );
});

export function mediaCount(product: Pick<Product, 'images' | 'video'>): number {
  return (product.images?.length ?? 0) + (product.video ? 1 : 0);
}
