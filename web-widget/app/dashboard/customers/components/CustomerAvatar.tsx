import React from 'react';

interface CustomerAvatarProps {
  name?: string | null;
  phone: string;
  size?: 'sm' | 'md' | 'lg';
}

const sizeClasses = {
  sm: 'w-8 h-8 text-xs',
  md: 'w-10 h-10 text-sm',
  lg: 'w-12 h-12 text-base',
};

function getInitials(name?: string | null, phone?: string): string {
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

export function CustomerAvatar({ name, phone, size = 'md' }: CustomerAvatarProps) {
  const initials = getInitials(name, phone);

  return (
    <div
      className={`flex items-center justify-center rounded-full font-semibold bg-primary/10 text-primary border border-primary/15 flex-shrink-0 ${sizeClasses[size]}`}
    >
      {initials}
    </div>
  );
}

