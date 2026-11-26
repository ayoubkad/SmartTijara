'use client';

import React, { useCallback, useEffect, useRef, useState } from 'react';
import { useI18n } from '@/lib/i18n';
import type { MessageAttachmentDTO } from '@/lib/api';
import { MessageAttachment } from './MessageAttachment';
import styles from './conversation-components.module.css';

function parseSlideIndex(target: Element): number | null {
  const idxAttr = (target as HTMLElement).dataset?.slideIndex;
  const idx = idxAttr !== undefined ? Number(idxAttr) : NaN;
  return Number.isInteger(idx) && idx >= 0 ? idx : null;
}

function clampSlideIndex(index: number, count: number): number {
  return Math.max(0, Math.min(count - 1, index));
}

function useCarouselSlidesState(carouselKey: string) {
  const [activeIndex, setActiveIndex] = useState(0);
  const [loadedSlides, setLoadedSlides] = useState<Set<number>>(() => new Set([0]));
  const prevCarouselKey = useRef(carouselKey);

  useEffect(() => {
    if (prevCarouselKey.current === carouselKey) return;
    prevCarouselKey.current = carouselKey;
    setActiveIndex(0);
    setLoadedSlides(new Set([0]));
  }, [carouselKey]);

  const markLoaded = useCallback((index: number) => {
    setLoadedSlides((current) => {
      if (current.has(index)) return current;
      const next = new Set(current);
      next.add(index);
      return next;
    });
  }, []);

  return { activeIndex, setActiveIndex, loadedSlides, markLoaded };
}

function markIntersectingSlides(entries: IntersectionObserverEntry[], markLoaded: (index: number) => void) {
  for (const entry of entries) {
    if (!entry.isIntersecting) continue;
    const idx = parseSlideIndex(entry.target);
    if (idx !== null) markLoaded(idx);
  }
}

function observeSlideNodes(observer: IntersectionObserver, nodes: (HTMLDivElement | null)[]) {
  for (const node of nodes) {
    if (node) observer.observe(node);
  }
}

function useSlideIntersectionObserver(
  trackRef: React.RefObject<HTMLDivElement | null>,
  slideRefs: React.MutableRefObject<(HTMLDivElement | null)[]>,
  markLoaded: (index: number) => void,
  carouselKey: string,
) {
  useEffect(() => {
    if (typeof IntersectionObserver === 'undefined' || !trackRef.current) return;
    const observer = new IntersectionObserver(
      (entries) => markIntersectingSlides(entries, markLoaded),
      { root: trackRef.current, threshold: 0.2 },
    );
    observeSlideNodes(observer, slideRefs.current);
    return () => observer.disconnect();
  }, [carouselKey, markLoaded, slideRefs, trackRef]);
}

function CarouselStepControls({ onStep }: { onStep: (direction: number) => void }) {
  const { t } = useI18n();
  return (
    <div className={styles.mediaCarouselControls}>
      <button type="button" onClick={() => onStep(-1)} aria-label={t('customers.media.previous')}>
        {t('customers.media.previous')}
      </button>
      <button type="button" onClick={() => onStep(1)} aria-label={t('customers.media.next')}>
        {t('customers.media.next')}
      </button>
    </div>
  );
}

export function ProductMediaCarousel({ attachments, conversationId }: {
  attachments: MessageAttachmentDTO[];
  conversationId?: string;
}) {
  const { t } = useI18n();
  const track = useRef<HTMLDivElement>(null);
  const slideRefs = useRef<(HTMLDivElement | null)[]>([]);
  const carouselKey = `${attachments[0]?.id ?? ''}:${attachments.length}`;
  const { activeIndex, setActiveIndex, loadedSlides, markLoaded } = useCarouselSlidesState(carouselKey);

  useSlideIntersectionObserver(track, slideRefs, markLoaded, carouselKey);

  const scrollBySlide = (direction: number) => {
    const nextIndex = clampSlideIndex(activeIndex + direction, attachments.length);
    setActiveIndex(nextIndex);
    markLoaded(nextIndex);
    const node = track.current;
    if (node && typeof node.scrollBy === 'function') {
      node.scrollBy({ left: direction * node.clientWidth, behavior: 'smooth' });
    }
  };

  const handleScroll = () => {
    const node = track.current;
    if (!node || !node.clientWidth) return;
    const visibleIndex = clampSlideIndex(Math.round(Math.abs(node.scrollLeft) / node.clientWidth), attachments.length);
    setActiveIndex(visibleIndex);
    markLoaded(visibleIndex);
  };

  return (
    <div className={styles.mediaCarouselWrap}>
      <div
        ref={track}
        className={styles.mediaCarousel}
        tabIndex={0}
        onScroll={handleScroll}
        aria-label={t('customers.media.gallery')}
      >
        {attachments.map((attachment, index) => (
          <div
            key={attachment.id}
            ref={(el) => { slideRefs.current[index] = el; }}
            data-slide-index={index}
            className={styles.mediaCarouselSlide}
          >
            {loadedSlides.has(index) ? (
              <MessageAttachment attachment={attachment} conversationId={conversationId} />
            ) : (
              <div className={styles.attachmentSkeleton} aria-hidden="true" />
            )}
          </div>
        ))}
      </div>
      {attachments.length > 1 && <CarouselStepControls onStep={scrollBySlide} />}
    </div>
  );
}
