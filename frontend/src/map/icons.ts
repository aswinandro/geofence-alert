/**
 * Asset symbols, drawn on a canvas at start-up so the map needs no sprite file and no request.
 * Arrows point north and are rotated by the heading; an asset without a heading is a dot.
 * Alerting assets differ in colour AND shape (a heavier outline), not by colour alone.
 */

export interface IconImage {
  width: number;
  height: number;
  data: Uint8Array;
}

export const PIXEL_RATIO = 2;
const SIZE = 18 * PIXEL_RATIO;

export const COLORS = {
  normal: '#38bdf8',
  alert: '#f87171',
  outlineNormal: '#0b1220',
  outlineAlert: '#ffffff',
} as const;

function draw(shape: 'arrow' | 'dot', alert: boolean): IconImage | null {
  const canvas = document.createElement('canvas');
  canvas.width = SIZE;
  canvas.height = SIZE;
  const ctx = canvas.getContext('2d');
  if (!ctx) {
    return null;
  }
  const c = SIZE / 2;
  ctx.lineJoin = 'round';
  ctx.lineWidth = (alert ? 3 : 2) * PIXEL_RATIO / 2;
  ctx.fillStyle = alert ? COLORS.alert : COLORS.normal;
  ctx.strokeStyle = alert ? COLORS.outlineAlert : COLORS.outlineNormal;
  ctx.beginPath();
  if (shape === 'arrow') {
    const r = SIZE * 0.42;
    ctx.moveTo(c, c - r);
    ctx.lineTo(c + r * 0.72, c + r * 0.85);
    ctx.lineTo(c, c + r * 0.45);
    ctx.lineTo(c - r * 0.72, c + r * 0.85);
    ctx.closePath();
  } else {
    ctx.arc(c, c, SIZE * 0.24, 0, Math.PI * 2);
  }
  ctx.fill();
  ctx.stroke();
  const image = ctx.getImageData(0, 0, SIZE, SIZE);
  return { width: SIZE, height: SIZE, data: new Uint8Array(image.data.buffer) };
}

export function assetIcons(): Record<string, IconImage> {
  const icons: Record<string, IconImage> = {};
  for (const shape of ['arrow', 'dot'] as const) {
    for (const alert of [false, true]) {
      const image = draw(shape, alert);
      if (image) {
        icons[iconName(shape === 'arrow', alert)] = image;
      }
    }
  }
  return icons;
}

export function iconName(hasHeading: boolean, alert: boolean): string {
  return `${hasHeading ? 'arrow' : 'dot'}-${alert ? 'alert' : 'normal'}`;
}
