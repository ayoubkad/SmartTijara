import { longRunningApi } from '@/lib/api';

export const MAX_PRODUCT_VIDEO_SECONDS = 25;
export const MAX_IMAGE_BYTES = 10 * 1024 * 1024;
export const MAX_VIDEO_BYTES = 50 * 1024 * 1024;
const IMAGE_COMPRESS_MIN_BYTES = 400 * 1024;
const IMAGE_COMPRESS_MAX_EDGE = 1080;
const IMAGE_COMPRESS_WEBP_QUALITY = 0.84;
const IMAGE_COMPRESS_JPEG_QUALITY = 0.85;

export interface ProductMediaInput {
  publicId: string;
  resourceType: 'image' | 'video';
  position: number;
  isCover: boolean;
  version?: number;
  cloudinarySignature?: string;
  format?: string;
  bytes?: number;
  width?: number;
  height?: number;
}

export interface SignedMediaUpload {
  cloudName: string;
  apiKey: string;
  timestamp: number;
  signature: string;
  folder: string;
  publicId: string;
  resourceType: 'image' | 'video';
  allowedFormats: string[];
  eager: string;
  maxFileSizeBytes: number;
  maxDurationSeconds?: number | null;
}

export type VideoDurationDecision = 'ok' | 'too_long' | 'invalid';

export function videoDurationDecision(duration: number): VideoDurationDecision {
  if (!Number.isFinite(duration) || duration <= 0) return 'invalid';
  if (duration > MAX_PRODUCT_VIDEO_SECONDS) return 'too_long';
  return 'ok';
}

export function readVideoDuration(file: File): Promise<number> {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const video = document.createElement('video');
    video.preload = 'metadata';
    video.onloadedmetadata = () => {
      const duration = video.duration;
      URL.revokeObjectURL(url);
      resolve(duration);
    };
    video.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error('products.media.videoUnreadable'));
    };
    video.src = url;
  });
}

function isValidMoveBounds<T>(items: T[], move: { from: number; to: number }): boolean {
  if (move.from === move.to) return false;
  if (move.from < 0 || move.from >= items.length) return false;
  return move.to >= 0 && move.to < items.length;
}

export function moveItem<T>(items: T[], from: number, to: number): T[] {
  if (!isValidMoveBounds(items, { from, to })) return items;
  const next = items.slice();
  const [item] = next.splice(from, 1);
  next.splice(to, 0, item);
  return next;
}

export function withSingleCover<T extends { isCover: boolean }>(items: T[], index: number): T[] {
  return items.map((item, position) => ({ ...item, isCover: position === index }));
}

const IMAGE_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp']);
const VIDEO_TYPES = new Set(['video/mp4', 'video/quicktime', 'video/webm']);
const IMAGE_EXTENSIONS = new Set(['jpg', 'jpeg', 'png', 'webp']);
const VIDEO_EXTENSIONS = new Set(['mp4', 'mov', 'webm']);

export interface DraftMediaImage {
  key: string;
  previewUrl: string;
  isCover: boolean;
  publicId?: string;
  file?: File;
  progress: number | null;
}

export interface DraftMediaVideo {
  key: string;
  previewUrl: string;
  posterUrl?: string;
  durationSeconds: number;
  publicId?: string;
  file?: File;
  progress: number | null;
}

export interface MediaSnapshot {
  images: DraftMediaImage[];
  video: DraftMediaVideo | null;
}

export class StagedUploadError extends Error {
  readonly uploadedPublicIds: string[];

  constructor(uploadedPublicIds: string[]) {
    super('products.media.uploadFailed');
    this.name = 'StagedUploadError';
    this.uploadedPublicIds = uploadedPublicIds;
  }
}

export function mediaFileIssue(file: File, kind: 'image' | 'video'): string | null {
  const extension = file.name.split('.').pop()?.toLowerCase() ?? '';
  const allowedTypes = kind === 'image' ? IMAGE_TYPES : VIDEO_TYPES;
  const allowedExtensions = kind === 'image' ? IMAGE_EXTENSIONS : VIDEO_EXTENSIONS;
  const typeOk = file.type ? allowedTypes.has(file.type) : allowedExtensions.has(extension);
  if (!typeOk) return 'products.media.formatRejected';
  const maxBytes = kind === 'image' ? MAX_IMAGE_BYTES : MAX_VIDEO_BYTES;
  if (file.size > maxBytes) return 'products.media.fileTooLarge';
  return null;
}

export function revokeLocalPreview(item: { file?: File; previewUrl: string } | null | undefined) {
  if (item?.file && item.previewUrl.startsWith('blob:')) URL.revokeObjectURL(item.previewUrl);
}

export async function discardStagedMedia(publicIds: string[]) {
  await Promise.all(publicIds.map((publicId) => longRunningApi.delete('/api/products/media/staged', { params: { publicId } }).catch(() => undefined)));
}

interface DecodedProductImage {
  width: number;
  height: number;
  source: CanvasImageSource;
  close: () => void;
}

interface WorkerCompressResponse {
  id: number;
  blob: Blob | null;
}

let activeWorker: Worker | null = null;
let nextWorkerJobId = 1;
const pendingWorkerJobs = new Map<number, { resolve: (blob: Blob | null) => void }>();

function clearPendingWorkerJobs() {
  for (const job of pendingWorkerJobs.values()) {
    job.resolve(null);
  }
  pendingWorkerJobs.clear();
  activeWorker = null;
}

async function getCompressionWorker(): Promise<Worker | null> {
  if (typeof Worker === 'undefined' || typeof OffscreenCanvas === 'undefined') {
    return null;
  }
  if (activeWorker) {
    return activeWorker;
  }
  try {
    const { spawnImageCompressWorker } = await import('./imageCompressWorkerClient');
    const worker = spawnImageCompressWorker();
    worker.onmessage = (event: MessageEvent<WorkerCompressResponse>) => {
      const entry = pendingWorkerJobs.get(event.data?.id);
      if (!entry) return;
      pendingWorkerJobs.delete(event.data.id);
      entry.resolve(event.data.blob ?? null);
    };
    worker.onerror = () => {
      clearPendingWorkerJobs();
    };
    activeWorker = worker;
    return worker;
  } catch {
    return null;
  }
}

interface EncodedCanvasImage {
  blob: Blob;
  mime: 'image/webp' | 'image/jpeg';
}

interface CanvasEncodeOptions {
  type: 'image/webp' | 'image/jpeg';
  quality: number;
}

function isSmallerNonEmptyBlob(blob: Blob | null, originalFile: File): blob is Blob {
  if (!blob || blob.size <= 0) return false;
  return blob.size < originalFile.size;
}

function toCompressedFile(encoded: EncodedCanvasImage, originalFile: File): File {
  const stem = originalFile.name.replace(/\.[^.]+$/, '') || 'product';
  const effectiveType = encoded.blob.type === 'image/webp' ? 'image/webp' : encoded.mime;
  const ext = effectiveType === 'image/webp' ? 'webp' : 'jpg';
  return new File([encoded.blob], `${stem}.${ext}`, {
    type: effectiveType,
    lastModified: originalFile.lastModified,
  });
}

async function compressImageInWorker(file: File): Promise<File | null> {
  const worker = await getCompressionWorker();
  if (!worker) return null;
  const id = nextWorkerJobId++;
  const blob = await new Promise<Blob | null>((resolve) => {
    pendingWorkerJobs.set(id, { resolve });
    try {
      worker.postMessage({
        id,
        file,
        maxEdge: IMAGE_COMPRESS_MAX_EDGE,
        webpQuality: IMAGE_COMPRESS_WEBP_QUALITY,
        jpegQuality: IMAGE_COMPRESS_JPEG_QUALITY,
      });
    } catch {
      pendingWorkerJobs.delete(id);
      resolve(null);
    }
  });
  if (!isSmallerNonEmptyBlob(blob, file)) {
    return null;
  }
  return toCompressedFile({ blob, mime: 'image/jpeg' }, file);
}

function canvasToBlob(canvas: HTMLCanvasElement, options: CanvasEncodeOptions): Promise<Blob | null> {
  return new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, options.type, options.quality));
}

function isEncodedWebpBlob(blob: Blob | null): blob is Blob {
  if (!blob || blob.size <= 0) return false;
  return blob.type === 'image/webp';
}

async function encodeCanvasWithFallback(canvas: HTMLCanvasElement): Promise<EncodedCanvasImage | null> {
  const webp = await canvasToBlob(canvas, { type: 'image/webp', quality: IMAGE_COMPRESS_WEBP_QUALITY });
  if (isEncodedWebpBlob(webp)) {
    return { blob: webp, mime: 'image/webp' };
  }
  const jpeg = await canvasToBlob(canvas, { type: 'image/jpeg', quality: IMAGE_COMPRESS_JPEG_QUALITY });
  if (!jpeg || jpeg.size <= 0) return null;
  return { blob: jpeg, mime: 'image/jpeg' };
}

function drawDecodedImageToCanvas(decoded: DecodedProductImage): HTMLCanvasElement | null {
  const largest = Math.max(decoded.width, decoded.height);
  if (!Number.isFinite(largest) || largest < 1) return null;
  const scale = Math.min(1, IMAGE_COMPRESS_MAX_EDGE / largest);
  const width = Math.max(1, Math.round(decoded.width * scale));
  const height = Math.max(1, Math.round(decoded.height * scale));
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const context = canvas.getContext('2d');
  if (!context) return null;
  context.fillStyle = '#ffffff';
  context.fillRect(0, 0, width, height);
  context.drawImage(decoded.source, 0, 0, width, height);
  return canvas;
}

async function compressProductImageOnCanvas(file: File): Promise<File> {
  try {
    const decoded = await decodeProductImage(file);
    try {
      const canvas = drawDecodedImageToCanvas(decoded);
      if (!canvas) return file;
      const encoded = await encodeCanvasWithFallback(canvas);
      if (!encoded || !isSmallerNonEmptyBlob(encoded.blob, file)) return file;
      return toCompressedFile(encoded, file);
    } finally {
      decoded.close();
    }
  } catch {
    return file;
  }
}

export async function compressProductImage(file: File): Promise<File> {
  if (file.size <= IMAGE_COMPRESS_MIN_BYTES) return file;
  const workerCompressed = await compressImageInWorker(file);
  if (workerCompressed) return workerCompressed;
  return compressProductImageOnCanvas(file);
}

async function decodeProductImage(file: File): Promise<DecodedProductImage> {
  if (typeof createImageBitmap === 'function') {
    const bitmap = await createImageBitmap(file);
    return { width: bitmap.width, height: bitmap.height, source: bitmap, close: () => bitmap.close() };
  }
  const url = URL.createObjectURL(file);
  const image = new Image();
  try {
    await new Promise<void>((resolve, reject) => {
      image.onload = () => resolve();
      image.onerror = () => reject(new Error('products.media.uploadFailed'));
      image.src = url;
    });
    return { width: image.naturalWidth, height: image.naturalHeight, source: image, close: () => URL.revokeObjectURL(url) };
  } catch (error) {
    URL.revokeObjectURL(url);
    throw error;
  }
}

interface PendingMediaJob {
  key: string;
  file?: File;
  existingPublicId?: string;
  resourceType: 'image' | 'video';
  position: number;
  isCover: boolean;
}

type SettledUpload = {
  ok: boolean;
  input?: ProductMediaInput;
  uploadedPublicId?: string;
};

export interface CloudinaryUploadResult {
  publicId?: string;
  version?: number;
  signature?: string;
  format?: string;
  bytes?: number;
  width?: number;
  height?: number;
}

interface BatchSignatureResponse {
  signatures: SignedMediaUpload[];
}

interface UploadByteProgress {
  key: string;
  bytes: number;
}

async function fetchBatchSignatures(uploadJobs: PendingMediaJob[]): Promise<SignedMediaUpload[]> {
  const { data } = await longRunningApi.post<BatchSignatureResponse>('/api/products/media/signatures', {
    items: uploadJobs.map((job) => ({ mediaType: job.resourceType })),
  });
  return data.signatures;
}

function buildPendingMediaJobs(snapshot: MediaSnapshot): PendingMediaJob[] {
  const jobs: PendingMediaJob[] = snapshot.images.map((image, position) => ({
    key: image.key,
    file: image.file,
    existingPublicId: image.publicId,
    resourceType: 'image',
    position,
    isCover: image.isCover,
  }));
  if (snapshot.video) {
    jobs.push({
      key: snapshot.video.key,
      file: snapshot.video.file,
      existingPublicId: snapshot.video.publicId,
      resourceType: 'video',
      position: 0,
      isCover: false,
    });
  }
  return jobs;
}

function buildExistingOnlyInputs(jobs: PendingMediaJob[]): ProductMediaInput[] {
  return jobs.map((job) => {
    if (!job.existingPublicId) throw new StagedUploadError([]);
    return {
      publicId: job.existingPublicId,
      resourceType: job.resourceType,
      position: job.position,
      isCover: job.isCover,
    };
  });
}

function toProductMediaInput(
  job: PendingMediaJob,
  signed: SignedMediaUpload,
  uploaded: CloudinaryUploadResult,
): ProductMediaInput {
  const input: ProductMediaInput = {
    publicId: signed.publicId,
    resourceType: job.resourceType,
    position: job.position,
    isCover: job.isCover,
  };
  if (uploaded.version !== undefined) input.version = uploaded.version;
  if (uploaded.signature) input.cloudinarySignature = uploaded.signature;
  if (uploaded.format) input.format = uploaded.format;
  if (uploaded.bytes !== undefined) input.bytes = uploaded.bytes;
  if (uploaded.width !== undefined) input.width = uploaded.width;
  if (uploaded.height !== undefined) input.height = uploaded.height;
  return input;
}

async function settleMediaJob(
  job: PendingMediaJob,
  uploadByKey: Map<string, { file: File; signed: SignedMediaUpload }>,
  onLoadedBytes: (update: UploadByteProgress) => void,
): Promise<SettledUpload> {
  if (!job.file) {
    if (!job.existingPublicId) return { ok: false };
    return {
      ok: true,
      input: {
        publicId: job.existingPublicId,
        resourceType: job.resourceType,
        position: job.position,
        isCover: job.isCover,
      },
    };
  }
  const entry = uploadByKey.get(job.key);
  if (!entry) return { ok: false };
  try {
    const uploaded = await uploadSignedMedia(entry.file, entry.signed, (ratio) => {
      onLoadedBytes({ key: job.key, bytes: ratio * entry.file.size });
    });
    onLoadedBytes({ key: job.key, bytes: entry.file.size });
    return {
      ok: true,
      uploadedPublicId: entry.signed.publicId,
      input: toProductMediaInput(job, entry.signed, uploaded),
    };
  } catch {
    return { ok: false, uploadedPublicId: entry.signed.publicId };
  }
}

export async function uploadProductMediaDraft(
  snapshot: MediaSnapshot,
  onProgress: (key: string, ratio: number | null) => void = () => {},
): Promise<{ media: ProductMediaInput[]; uploadedPublicIds: string[] }> {
  const jobs = buildPendingMediaJobs(snapshot);
  const uploadJobs = jobs.filter((job): job is PendingMediaJob & { file: File } => Boolean(job.file));
  if (uploadJobs.length === 0) {
    return { media: buildExistingOnlyInputs(jobs), uploadedPublicIds: [] };
  }

  const sizes = new Map<string, number>();
  const loaded = new Map<string, number>();
  const clearProgress = () => {
    for (const job of uploadJobs) onProgress(job.key, null);
  };
  const report = () => {
    let total = 0;
    let transferred = 0;
    for (const job of uploadJobs) {
      const size = sizes.get(job.key) ?? job.file.size;
      total += size;
      transferred += Math.min(loaded.get(job.key) ?? 0, size);
    }
    const ratio = total > 0 ? transferred / total : 0;
    for (const job of uploadJobs) onProgress(job.key, ratio);
  };
  for (const job of uploadJobs) {
    sizes.set(job.key, job.file.size);
    loaded.set(job.key, 0);
  }
  report();

  let signatures: SignedMediaUpload[] = [];
  let compressedFiles: File[] = [];
  try {
    [signatures, compressedFiles] = await Promise.all([
      fetchBatchSignatures(uploadJobs),
      Promise.all(
        uploadJobs.map((job) =>
          job.resourceType === 'image' ? compressProductImage(job.file) : Promise.resolve(job.file),
        ),
      ),
    ]);
  } catch {
    clearProgress();
    throw new StagedUploadError(signatures.map((sig) => sig.publicId));
  }

  if (signatures.length !== uploadJobs.length) {
    clearProgress();
    throw new StagedUploadError(signatures.map((sig) => sig.publicId));
  }

  const uploadedPublicIds = signatures.map((sig) => sig.publicId);
  const uploadByKey = new Map<string, { file: File; signed: SignedMediaUpload }>();
  uploadJobs.forEach((job, idx) => {
    const file = compressedFiles[idx];
    sizes.set(job.key, file.size);
    uploadByKey.set(job.key, { file, signed: signatures[idx] });
  });
  report();

  const onLoadedBytes = (update: UploadByteProgress) => {
    loaded.set(update.key, update.bytes);
    report();
  };
  const settled = await Promise.all(jobs.map((job) => settleMediaJob(job, uploadByKey, onLoadedBytes)));

  clearProgress();
  if (settled.some((item) => !item.ok)) throw new StagedUploadError(uploadedPublicIds);
  return { media: settled.flatMap((item) => (item.input ? [item.input] : [])), uploadedPublicIds };
}

function buildSignedUploadFormData(file: File, signed: SignedMediaUpload): FormData {
  const body = new FormData();
  const folder = signed.folder;
  const storedId = signed.publicId;
  const shortId = folder && storedId.startsWith(`${folder}/`) ? storedId.slice(folder.length + 1) : storedId;
  body.append('file', file);
  body.append('api_key', signed.apiKey);
  body.append('timestamp', String(signed.timestamp));
  body.append('public_id', shortId);
  if (folder && shortId !== storedId) body.append('folder', folder);
  body.append('eager', signed.eager);
  body.append('eager_async', 'true');
  body.append('allowed_formats', signed.allowedFormats.join(','));
  body.append('signature', signed.signature);
  return body;
}

function extractCloudinaryStringFields(parsed: Record<string, unknown>) {
  return {
    publicId: typeof parsed.public_id === 'string' ? parsed.public_id : undefined,
    signature: typeof parsed.signature === 'string' ? parsed.signature : undefined,
    format: typeof parsed.format === 'string' ? parsed.format : undefined,
  };
}

function extractCloudinaryNumberFields(parsed: Record<string, unknown>) {
  return {
    version: typeof parsed.version === 'number' ? parsed.version : undefined,
    bytes: typeof parsed.bytes === 'number' ? parsed.bytes : undefined,
    width: typeof parsed.width === 'number' ? parsed.width : undefined,
    height: typeof parsed.height === 'number' ? parsed.height : undefined,
  };
}

function parseCloudinaryUploadResponse(request: XMLHttpRequest): CloudinaryUploadResult {
  let parsed: Record<string, unknown> = {};
  try {
    if (request.responseText) {
      parsed = JSON.parse(request.responseText) as Record<string, unknown>;
    }
  } catch {
    parsed = {};
  }
  return {
    ...extractCloudinaryStringFields(parsed),
    ...extractCloudinaryNumberFields(parsed),
  };
}

export function uploadSignedMedia(
  file: File,
  signed: SignedMediaUpload,
  onProgress: (ratio: number) => void,
): Promise<CloudinaryUploadResult> {
  return new Promise((resolve, reject) => {
    const body = buildSignedUploadFormData(file, signed);
    const request = new XMLHttpRequest();
    request.open('POST', `https://api.cloudinary.com/v1_1/${signed.cloudName}/${signed.resourceType}/upload`);
    request.upload.onprogress = (event) => {
      if (event.lengthComputable) onProgress(event.loaded / event.total);
    };
    request.onload = () => {
      if (request.status >= 200 && request.status < 300) {
        resolve(parseCloudinaryUploadResponse(request));
      } else {
        reject(new Error('products.media.uploadFailed'));
      }
    };
    request.onerror = () => reject(new Error('products.media.uploadFailed'));
    request.send(body);
  });
}
