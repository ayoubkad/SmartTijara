import React from 'react';

export interface SkeletonProps extends React.HTMLAttributes<HTMLDivElement> {
  variant?: 'circle' | 'text' | 'line' | 'rect' | 'card';
}

export function Skeleton({
  variant,
  className = '',
  ...props
}: SkeletonProps) {
  const variantStyles: Record<string, string> = {
    circle: 'rounded-full shrink-0',
    text: 'h-4 rounded-md',
    line: 'h-3 rounded-md',
    rect: 'rounded-xl',
    card: 'rounded-xl',
  };

  const variantClass = variant ? variantStyles[variant] || '' : '';

  return (
    <div
      aria-hidden="true"
      className={`skeleton bg-slate-200/70 dark:bg-white/[0.07] ${variantClass} ${className}`.trim()}
      {...props}
    />
  );
}
