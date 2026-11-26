'use client';

import type { ReactNode } from 'react';
import { GlassSurface } from '@/components/ui/commerce';
import styles from '../customers.module.css';

/** A single CSS material plane; child inputs and send behavior stay unchanged. */
export function ComposerGlass({ children }: { children: ReactNode }) {
  return (
    <GlassSurface variant="floating" className={styles.composerField}>
      {children}
    </GlassSurface>
  );
}
