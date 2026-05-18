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

function stringToHslColor(str: string, s: number = 60, l: number = 60): string {
  let hash = 0;
  for (let i = 0; i < str.length; i++) {
    hash = str.charCodeAt(i) + ((hash << 5) - hash);
  }
  const h = hash % 360;
  return `hsl(${h}, ${s}%, ${l}%)`;
}

export function CustomerAvatar({ name, phone, size = 'md' }: CustomerAvatarProps) {
  const initials = getInitials(name, phone);
  const identifier = name || phone || 'unknown';
  const bgColor = stringToHslColor(identifier);

  return (
    <div
      className={`flex items-center justify-center rounded-full font-medium text-white flex-shrink-0 ${sizeClasses[size]}`}
      style={{ backgroundColor: bgColor }}
    >
      {initials}
    </div>
  );
}

