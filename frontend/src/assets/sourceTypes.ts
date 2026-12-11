import type { SourceType, TrackPoint } from '../api/types';

export const SOURCE_TYPES: readonly SourceType[] = ['SATELLITE', 'GROUND', 'MOBILE', 'UNKNOWN'];

const LABELS: Record<SourceType, string> = {
  SATELLITE: 'Satellite',
  GROUND: 'Ground',
  MOBILE: 'Mobile',
  UNKNOWN: 'Unknown',
};

export function sourceTypeLabel(type: SourceType | undefined): string {
  return type ? LABELS[type] : 'not reported';
}

export function parseSourceType(value: string): SourceType | null {
  return (SOURCE_TYPES as readonly string[]).includes(value) ? (value as SourceType) : null;
}

/**
 * Points that match the filter. The server already filters; this guards the rolling-upgrade
 * window, when a 1.0.0 instance ignores ?sourceType= and sends points without a type: those
 * are left out rather than shown as matching.
 */
export function matchingPoints(points: TrackPoint[], filter: SourceType | null): TrackPoint[] {
  return filter === null ? points : points.filter((p) => p.sourceType === filter);
}

/** "Satellite 12, Ground 3": the source types in a track, in a fixed order, without zero counts. */
export function sourceTypeSummary(points: TrackPoint[]): string {
  const counts = new Map<SourceType | undefined, number>();
  for (const p of points) {
    counts.set(p.sourceType, (counts.get(p.sourceType) ?? 0) + 1);
  }
  const parts: string[] = [];
  for (const type of [...SOURCE_TYPES, undefined]) {
    const n = counts.get(type);
    if (n) parts.push(`${sourceTypeLabel(type)} ${n}`);
  }
  return parts.join(', ');
}
