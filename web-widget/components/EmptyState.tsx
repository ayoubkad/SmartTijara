'use client';

import React from 'react';
import Link from 'next/link';

export interface EmptyStateProps {
  icon: React.ElementType;
  title: string;
  description: string;
  action?: {
    label: string;
    onClick?: () => void;
    href?: string;
    icon?: React.ElementType;
  };
  className?: string;
}

export function EmptyState({
  icon: Icon,
  title,
  description,
  action,
  className = '',
}: EmptyStateProps) {
  const ActionIcon = action?.icon;

  return (
    <div className={`flex flex-col items-center justify-center rounded-xl border border-border bg-card px-6 py-12 text-center shadow-xs ${className}`}>
      <div className="flex h-12 w-12 items-center justify-center rounded-xl bg-accent text-primary ring-1 ring-primary/15 dark:bg-emerald-500/15 dark:text-emerald-400 dark:ring-emerald-500/25">
        <Icon className="h-6 w-6" />
      </div>
      <h3 className="mt-4 text-base font-semibold tracking-tight text-foreground">{title}</h3>
      <p className="mt-1.5 max-w-sm text-sm text-muted-foreground leading-relaxed">{description}</p>
      {action && (
        <div className="mt-5">
          {action.href ? (
            <Link
              href={action.href}
              className="ui-button ui-button--primary px-4 py-2"
            >
              {ActionIcon && <ActionIcon className="h-4 w-4" />}
              {action.label}
            </Link>
          ) : (
            <button
              type="button"
              onClick={action.onClick}
              className="ui-button ui-button--primary cursor-pointer px-4 py-2"
            >
              {ActionIcon && <ActionIcon className="h-4 w-4" />}
              {action.label}
            </button>
          )}
        </div>
      )}
    </div>
  );
}
