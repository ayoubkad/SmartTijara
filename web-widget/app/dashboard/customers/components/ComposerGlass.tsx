'use client';

import { useEffect, useId, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { GlassSurface } from '@/components/ui/commerce';
import styles from '../customers.module.css';

type EdgeMap = { width: number; height: number; uri: string };

/** Rounded-rectangle edge refraction, adapted from Zettersten's liquid-glass SDF technique. */
function createEdgeMap(width: number, height: number, radius: number): EdgeMap | null {
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const context = canvas.getContext('2d');
  if (!context) return null;
  const pixels = context.createImageData(width, height);
  const bezel = Math.min(12, radius - 2);

  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const cx = x + .5 - width / 2;
      const cy = y + .5 - height / 2;
      const qx = Math.abs(cx) - (width / 2 - radius);
      const qy = Math.abs(cy) - (height / 2 - radius);
      const ox = Math.max(qx, 0);
      const oy = Math.max(qy, 0);
      const length = Math.hypot(ox, oy);
      const distance = Math.min(Math.max(qx, qy), 0) + length - radius;
      const edge = distance <= 0 ? Math.max(0, Math.min(1, 1 + distance / bezel)) : 0;
      const strength = edge * edge * (3 - 2 * edge);
      const nx = length > 0 ? ox / length * Math.sign(cx) : qx > qy ? Math.sign(cx) : 0;
      const ny = length > 0 ? oy / length * Math.sign(cy) : qx > qy ? 0 : Math.sign(cy);
      const offset = (y * width + x) * 4;
      pixels.data[offset] = 128 + nx * strength * 127;
      pixels.data[offset + 1] = 128 + ny * strength * 127;
      pixels.data[offset + 2] = 128;
      pixels.data[offset + 3] = 255;
    }
  }

  context.putImageData(pixels, 0, 0);
  return { width, height, uri: canvas.toDataURL('image/png') };
}

export function ComposerGlass({ children }: { children: ReactNode }) {
  const filterId = `composer-lens-${useId().replace(/:/g, '')}`;
  const layerRef = useRef<HTMLSpanElement>(null);
  const [edgeMap, setEdgeMap] = useState<EdgeMap | null>(null);

  useEffect(() => {
    const field = layerRef.current?.parentElement;
    if (!field) return;
    // Syntax support alone does not prove that an engine renders SVG backdrop URLs.
    const chromium = /(?:Chrome|Chromium|Edg)\//.test(navigator.userAgent);
    if (!chromium || !CSS.supports('backdrop-filter', 'url(#composer-lens)')) return;

    const transparency = matchMedia('(prefers-reduced-transparency: reduce)');
    const forcedColors = matchMedia('(forced-colors: active)');
    const app = field.closest('.commerce-app');
    let previousSize = '';
    let frame = 0;
    const update = () => {
      if (transparency.matches || forcedColors.matches || app?.getAttribute('data-reduce-transparency') === 'true') {
        previousSize = '';
        setEdgeMap(null);
        return;
      }
      const width = Math.round(field.clientWidth);
      const height = Math.round(field.clientHeight);
      if (width <= 0 || height <= 0) return;
      const radius = Math.min(parseFloat(getComputedStyle(field).borderRadius), height / 2);
      const size = `${width}:${height}:${radius}`;
      if (size === previousSize) return;
      previousSize = size;
      setEdgeMap(createEdgeMap(width, height, radius));
    };
    const schedule = () => {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(update);
    };
    const resize = new ResizeObserver(schedule);
    resize.observe(field);
    const preference = new MutationObserver(schedule);
    if (app) preference.observe(app, { attributes: true, attributeFilter: ['data-reduce-transparency'] });
    transparency.addEventListener('change', schedule);
    forcedColors.addEventListener('change', schedule);
    update();
    return () => {
      cancelAnimationFrame(frame);
      resize.disconnect();
      preference.disconnect();
      transparency.removeEventListener('change', schedule);
      forcedColors.removeEventListener('change', schedule);
    };
  }, []);

  const lensStyle = edgeMap ? { '--composer-refraction-filter': `url("#${filterId}") blur(8px) saturate(1.25)` } as CSSProperties : undefined;

  return (
    <GlassSurface variant="floating" className={styles.composerField} data-glass={edgeMap ? 'refraction' : 'frosted'}>
      {edgeMap && (
        <svg width="0" height="0" className={styles.glassDefinitions} aria-hidden="true" focusable="false">
          <defs>
            <filter id={filterId} x="0%" y="0%" width="100%" height="100%" colorInterpolationFilters="sRGB">
              <feImage href={edgeMap.uri} x="0" y="0" width={edgeMap.width} height={edgeMap.height} preserveAspectRatio="none" result="edges" />
              <feDisplacementMap in="SourceGraphic" in2="edges" scale="-32" xChannelSelector="R" yChannelSelector="G" />
            </filter>
          </defs>
        </svg>
      )}
      <span ref={layerRef} className={styles.glassRefraction} style={lensStyle} aria-hidden="true" />
      {children}
    </GlassSurface>
  );
}
