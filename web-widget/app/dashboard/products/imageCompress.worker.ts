interface WorkerCompressRequest {
  id: number;
  file: File;
  maxEdge: number;
  webpQuality: number;
  jpegQuality: number;
}

interface WorkerCompressResponse {
  id: number;
  blob: Blob | null;
}

interface WorkerGlobalScopeLike {
  onmessage: ((event: MessageEvent<WorkerCompressRequest>) => Promise<void> | void) | null;
  postMessage: (message: WorkerCompressResponse) => void;
}

const workerScope = (typeof self !== 'undefined' ? self : globalThis) as unknown as WorkerGlobalScopeLike;

function isValidWebpBlob(blob: Blob | null): blob is Blob {
  if (!blob || blob.size <= 0) return false;
  return blob.type === 'image/webp';
}

function isUsefulSmallerBlob(blob: Blob | null, originalSize: number): blob is Blob {
  if (!blob || blob.size <= 0) return false;
  return blob.size < originalSize;
}

async function encodeWithFallback(
  canvas: OffscreenCanvas,
  webpQuality: number,
  jpegQuality: number,
): Promise<Blob | null> {
  const webp = await canvas.convertToBlob({ type: 'image/webp', quality: webpQuality });
  if (isValidWebpBlob(webp)) {
    return webp;
  }
  const jpeg = await canvas.convertToBlob({ type: 'image/jpeg', quality: jpegQuality });
  return jpeg && jpeg.size > 0 ? jpeg : null;
}

function renderScaledCanvas(bitmap: ImageBitmap, maxEdge: number): OffscreenCanvas | null {
  const largest = Math.max(bitmap.width, bitmap.height);
  if (!Number.isFinite(largest) || largest < 1) return null;
  const scale = Math.min(1, maxEdge / largest);
  const width = Math.max(1, Math.round(bitmap.width * scale));
  const height = Math.max(1, Math.round(bitmap.height * scale));
  const canvas = new OffscreenCanvas(width, height);
  const context = canvas.getContext('2d');
  if (!context) return null;
  context.fillStyle = '#ffffff';
  context.fillRect(0, 0, width, height);
  context.drawImage(bitmap, 0, 0, width, height);
  return canvas;
}

async function compressBitmapRequest(req: WorkerCompressRequest): Promise<Blob | null> {
  const bitmap = await createImageBitmap(req.file);
  try {
    const canvas = renderScaledCanvas(bitmap, req.maxEdge);
    if (!canvas) return null;
    const blob = await encodeWithFallback(canvas, req.webpQuality, req.jpegQuality);
    return isUsefulSmallerBlob(blob, req.file.size) ? blob : null;
  } finally {
    bitmap.close();
  }
}

workerScope.onmessage = async (event: MessageEvent<WorkerCompressRequest>) => {
  const { id } = event.data;
  try {
    const blob = await compressBitmapRequest(event.data);
    workerScope.postMessage({ id, blob });
  } catch {
    workerScope.postMessage({ id, blob: null });
  }
};
