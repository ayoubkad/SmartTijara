'use client';

import { useLayoutEffect, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import styles from '../customers.module.css';

/** Move only presentation into the shell; the workspace and its dialogs stay mounted. */
export function WorkspaceHeaderAction({ title, children }: { title: string; children: ReactNode }) {
  const [target, setTarget] = useState<HTMLElement | null>(null);
  useLayoutEffect(() => {
    if (typeof document !== 'undefined') setTarget(document.getElementById('dashboard-page-actions'));
  }, []);
  return target ? createPortal(children, target) : (
    <div className={styles.pageHeader}><h1 className="text-base font-semibold">{title}</h1>{children}</div>
  );
}
