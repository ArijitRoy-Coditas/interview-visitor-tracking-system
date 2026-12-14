/** Longest side of a check-in photo (px). The server re-encodes to the same limit. */
export const MAX_PHOTO_SIDE = 1024;
export const PHOTO_QUALITY = 0.8;

/**
 * Size after scaling so the long side is at most `max` (aspect ratio kept, never enlarged, never below 1 px).
 * Pure arithmetic, so it can be tested without a canvas.
 */
export function fitWithin(width: number, height: number, max: number = MAX_PHOTO_SIDE): { width: number; height: number } {
  if (!(width > 0) || !(height > 0)) return { width: 0, height: 0 };
  const scale = Math.min(1, max / Math.max(width, height));
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
}

export function canvasToJpeg(canvas: HTMLCanvasElement, quality = PHOTO_QUALITY): Promise<Blob> {
  return new Promise((resolve, reject) => {
    canvas.toBlob((b) => (b ? resolve(b) : reject(new Error('Could not encode the photo.'))), 'image/jpeg', quality);
  });
}

/** Draw any image source onto a canvas of at most MAX_PHOTO_SIDE and encode it as JPEG. */
export async function drawToJpeg(source: CanvasImageSource, srcWidth: number, srcHeight: number): Promise<Blob> {
  const { width, height } = fitWithin(srcWidth, srcHeight);
  if (!width) throw new Error('The image has no size.');
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error('Canvas is not available in this browser.');
  ctx.drawImage(source, 0, 0, width, height);
  return canvasToJpeg(canvas);
}

/** Same downscale + re-encode step for a file chosen from disk / the phone's camera app. */
export async function fileToJpeg(file: File): Promise<Blob> {
  if (typeof createImageBitmap === 'function') {
    const bmp = await createImageBitmap(file); // honours EXIF orientation in current browsers
    try { return await drawToJpeg(bmp, bmp.width, bmp.height); } finally { bmp.close?.(); }
  }
  const url = URL.createObjectURL(file);
  try {
    const img = await new Promise<HTMLImageElement>((resolve, reject) => {
      const i = new Image();
      i.onload = () => resolve(i);
      i.onerror = () => reject(new Error('That file is not an image.'));
      i.src = url;
    });
    return await drawToJpeg(img, img.naturalWidth, img.naturalHeight);
  } finally { URL.revokeObjectURL(url); }
}
