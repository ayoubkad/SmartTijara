'use client';

import React, { useState } from 'react';

interface CustomerAvatarProps {
  name?: string | null;
  phone: string | null;
  avatarUrl?: string | null;
  size?: 'sm' | 'md' | 'lg';
}

const sizeClasses = {
  sm: 'w-8 h-8 text-xs',
  md: 'w-10 h-10 text-sm',
  lg: 'w-12 h-12 text-base',
};

function getInitials(name?: string | null, phone?: string | null): string {
  if (name) {
    const parts = name.trim().split(/\s+/);
    if (parts.length > 1) {
      return (parts[0][0] + parts[parts.length - 1][0]).toUpperCase();
    }
    return name.slice(0, 2).toUpperCase();
  }
  if (phone) {
    return phone.slice(-2);
  }
  return '?';
}

export function CustomerAvatar({ name, phone, avatarUrl, size = 'md' }: CustomerAvatarProps) {
  const [hasError, setHasError] = useState(false);

  if (avatarUrl && !hasError) {
    return (
      <img
        src={avatarUrl}
        alt={name || phone || ''}
        onError={() => setHasError(true)}
        className={`${sizeClasses[size]} rounded-full object-cover ring-1 ring-slate-200/80 dark:ring-slate-700/80 flex-shrink-0`}
      />
    );
  }

  const initials = getInitials(name, phone);

  return (
    <div
      className={`flex items-center justify-center rounded-full font-semibold bg-muted text-foreground border border-border flex-shrink-0 ${sizeClasses[size]}`}
    >
      {initials}
    </div>
  );
}
