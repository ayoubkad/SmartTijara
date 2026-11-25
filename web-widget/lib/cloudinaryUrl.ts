const CLOUDINARY_PUBLIC_RE = /^https:\/\/res\.cloudinary\.com\/([^/?#]+)\/(image|video)\/upload\/([^?#]+)$/;
const TRANSFORM_SEGMENT_RE = /^(?:[a-z]{1,3}_[^/,]+)(?:,[a-z]{1,3}_[^/,]+)*$/i;

function rewriteCloudinaryUpload(
  rawUrl: string,
  expectedKind: 'image' | 'video',
  transform: string,
  forceJpgExt = false,
): string {
  if (!rawUrl || typeof rawUrl !== 'string') return rawUrl;
  const match = CLOUDINARY_PUBLIC_RE.exec(rawUrl);
  if (!match) return rawUrl;
  const [, cloudName, kind, remainder] = match;
  if (kind !== expectedKind) return rawUrl;
  const segments = remainder.split('/').filter(Boolean);
  if (segments.length === 0) return rawUrl;
  if (segments[0].startsWith('s--')) return rawUrl;

  const rest =
    segments.length > 1 && !segments[0].includes('.') && TRANSFORM_SEGMENT_RE.test(segments[0])
      ? segments.slice(1)
      : segments;
  if (rest.length === 0) return rawUrl;

  if (forceJpgExt) {
    const last = rest[rest.length - 1];
    rest[rest.length - 1] = last.replace(/\.(mp4|mov|webm)$/i, '.jpg');
  }
  return `https://res.cloudinary.com/${cloudName}/${kind}/upload/${transform}/${rest.join('/')}`;
}

export function isPublicCloudinaryUploadUrl(url: string | null | undefined): boolean {
  if (!url || typeof url !== 'string') return false;
  const match = CLOUDINARY_PUBLIC_RE.exec(url);
  if (!match) return false;
  const firstSegment = match[3].split('/')[0] ?? '';
  return !firstSegment.startsWith('s--');
}

export function toCloudinaryImageUrl(
  rawUrl: string,
  opts: { width: number; square?: boolean },
): string {
  const width = Math.max(1, Math.round(opts.width));
  const transform = opts.square
    ? `f_auto,q_auto,w_${width},h_${width},c_fill,g_auto`
    : `f_auto,q_auto,w_${width},c_limit`;
  return rewriteCloudinaryUpload(rawUrl, 'image', transform, false);
}

export function toCloudinaryVideoPosterUrl(rawUrl: string, width = 640): string {
  const safeWidth = Math.max(1, Math.round(width));
  return rewriteCloudinaryUpload(rawUrl, 'video', `so_0,f_auto,q_auto,w_${safeWidth}`, true);
}

export function cloudinarySquareThumbLoader({ src, width }: { src: string; width: number }): string {
  return toCloudinaryImageUrl(src, { width: Math.min(256, Math.max(128, width)), square: true });
}

export function cloudinaryContainThumbLoader({ src, width }: { src: string; width: number }): string {
  return toCloudinaryImageUrl(src, { width: Math.min(256, Math.max(160, width)) });
}
