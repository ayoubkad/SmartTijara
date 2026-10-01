'use client';

import { useEffect, useRef } from 'react';

/** Static geometry; only light moves. CSS owns layout and responsive composition. */
export default function HeroAtmosphere() {
  const sceneRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const scene = sceneRef.current;
    if (!scene) return;
    const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');
    let visible = false;
    const sync = () => {
      scene.dataset.motion = visible && !document.hidden && !reducedMotion.matches ? 'running' : 'paused';
    };
    const observer = new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting && entry.intersectionRatio >= 0.1;
      sync();
    }, { threshold: [0, 0.1] });
    observer.observe(scene);
    reducedMotion.addEventListener('change', sync);
    document.addEventListener('visibilitychange', sync);
    sync();
    return () => {
      observer.disconnect();
      reducedMotion.removeEventListener('change', sync);
      document.removeEventListener('visibilitychange', sync);
    };
  }, []);

  return (
    <div ref={sceneRef} className="hero-atmosphere" data-motion="paused" aria-hidden="true">
      <div className="hero-ambient-bloom" />
      <div className="hero-perspective-container">
        <picture className="hero-upper-grid">
          <source media="(max-width: 600px)" srcSet="/images/hero/hero-mobile-upper-base.svg" />
          <source media="(max-width: 1024px)" srcSet="/images/hero/hero-tablet-upper-base.svg" />
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/images/hero/hero-grid-upper-base.svg" alt="" width={1680} height={280} />
        </picture>
        <picture className="hero-lower-grid-base">
          <source media="(max-width: 600px)" srcSet="/images/hero/hero-mobile-lower-base.svg" />
          <source media="(max-width: 1024px)" srcSet="/images/hero/hero-tablet-lower-base.svg" />
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/images/hero/hero-grid-lower-base.svg" alt="" width={1680} height={192} />
        </picture>
        {[1, 2, 3].map(pass => (
          <div key={pass} className={`hero-moving-line-layer hero-moving-line-layer-0${pass}`}>
            <div className="hero-line-band" />
          </div>
        ))}
        <div className="hero-moving-ray-layer"><div className="hero-ray-band" /></div>
        <div className="hero-horizon-radial-beam" />
        <div className="hero-horizon-diffusion" />
        <div className="hero-horizon-bloom" />
        <div className="hero-horizon-core"><div className="hero-horizon-line" /></div>
        <div className="hero-foreground-fade" />
      </div>
    </div>
  );
}
