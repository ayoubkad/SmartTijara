export function spawnImageCompressWorker(): Worker {
  return new Worker(new URL('./imageCompress.worker.ts', import.meta.url));
}
