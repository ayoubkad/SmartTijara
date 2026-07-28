/**
 * Formats timestamps into human-readable French relative time strings.
 * Gracefully switches units across minute, hour, day, and calendar date boundaries.
 */
export function formatRelativeTime(
  value: string | number | Date | null | undefined,
  options: { fallback?: string; now?: Date } = {}
): string {
  const { fallback = 'Aucun message', now = new Date() } = options;

  if (!value) {
    return fallback;
  }

  const date = new Date(value);
  if (isNaN(date.getTime())) {
    return fallback;
  }

  const diffMs = now.getTime() - date.getTime();
  if (diffMs < 0) {
    return 'À l\'instant';
  }

  const minutes = Math.floor(diffMs / 60_000);
  if (minutes < 1) {
    return 'il y a 1 min';
  }
  if (minutes < 60) {
    return `il y a ${minutes} min`;
  }

  const hours = Math.floor(minutes / 60);
  if (hours < 24) {
    return `il y a ${hours} h`;
  }

  const days = Math.floor(hours / 24);
  if (days < 7) {
    return `il y a ${days} ${days === 1 ? 'jour' : 'jours'}`;
  }

  // >= 7 days: format exact date in French
  return `depuis le ${new Intl.DateTimeFormat('fr-FR', {
    day: 'numeric',
    month: 'short',
  }).format(date)}`;
}
