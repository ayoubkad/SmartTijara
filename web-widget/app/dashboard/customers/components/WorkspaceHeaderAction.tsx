'use client';

import { type ReactNode } from 'react';
import styles from '../customers.module.css';

/** Renders page-level action directly in the customer panel header. */
export function WorkspaceHeaderAction({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div className={styles.pageHeader}>
      <h1 className="text-base font-semibold text-foreground">{title}</h1>
      {children}
    </div>
  );
}
