// Image helpers for the Node simulations: decode/encode through ffmpeg, and
// the bilinear resize the browser's drawImage does for the crowd tiles.
import { spawnSync, spawn } from 'node:child_process';

/** Decodes an image file to { data: RGBA Uint8Array, width, height }. */
export function readImage(file) {
  const probe = spawnSync('ffprobe', ['-v', 'error', '-show_entries', 'stream=width,height', '-of', 'csv=p=0', file]);
  const [width, height] = String(probe.stdout).trim().split(',').map(Number);
  const out = spawnSync('ffmpeg', ['-v', 'error', '-i', file, '-f', 'rawvideo', '-pix_fmt', 'rgba', '-'], { maxBuffer: 1 << 30 });
  return { data: new Uint8Array(out.stdout.buffer, out.stdout.byteOffset, out.stdout.length), width, height };
}

/** Yields RGBA frames of an MJPEG/any video file, one at a time. */
export async function* readFrames(file, width, height) {
  const proc = spawn('ffmpeg', ['-v', 'error', '-i', file, '-f', 'rawvideo', '-pix_fmt', 'rgba', '-']);
  const size = width * height * 4;
  let buf = Buffer.alloc(0);
  for await (const chunk of proc.stdout) {
    buf = Buffer.concat([buf, chunk]);
    while (buf.length >= size) {
      yield new Uint8Array(buf.subarray(0, size));
      buf = buf.subarray(size);
    }
  }
}

/** Region `r` ({x, y, w, h}) of an RGBA image, resized to size×size. */
export function resizeRegion(src, sw, sh, r, size, out = new Uint8Array(size * size * 4)) {
  const fx = r.w / size, fy = r.h / size;
  for (let y = 0; y < size; y++) {
    const syf = Math.min(sh - 1, Math.max(0, r.y + (y + 0.5) * fy - 0.5));
    const y0 = Math.floor(syf), y1 = Math.min(sh - 1, y0 + 1), wy = syf - y0;
    for (let x = 0; x < size; x++) {
      const sxf = Math.min(sw - 1, Math.max(0, r.x + (x + 0.5) * fx - 0.5));
      const x0 = Math.floor(sxf), x1 = Math.min(sw - 1, x0 + 1), wx = sxf - x0;
      const a = (y0 * sw + x0) * 4, b = (y0 * sw + x1) * 4, c = (y1 * sw + x0) * 4, d = (y1 * sw + x1) * 4;
      const o = (y * size + x) * 4;
      for (let k = 0; k < 3; k++) {
        out[o + k] = (src[a + k] * (1 - wx) + src[b + k] * wx) * (1 - wy) + (src[c + k] * (1 - wx) + src[d + k] * wx) * wy;
      }
      out[o + 3] = 255;
    }
  }
  return out;
}

/** Same image, scaled to `width` wide (for the clothing-colour sampler). */
export function resizeImage(src, sw, sh, width) {
  const height = Math.max(1, Math.round((width * sh) / sw));
  const out = new Uint8Array(width * height * 4);
  const fx = sw / width, fy = sh / height;
  for (let y = 0; y < height; y++) {
    const sy = Math.min(sh - 1, Math.floor((y + 0.5) * fy));
    for (let x = 0; x < width; x++) {
      const sx = Math.min(sw - 1, Math.floor((x + 0.5) * fx));
      out.set(src.subarray((sy * sw + sx) * 4, (sy * sw + sx) * 4 + 4), (y * width + x) * 4);
    }
  }
  return { data: out, width, height };
}
