import type { ZoneFeature } from '../api/types';

export type Position = [number, number];

/**
 * Makes a track continuous across the 180° meridian: each longitude is shifted by ±360 so that
 * consecutive points are never more than 180° apart. Without this, a track from 179.9 to -179.9
 * would be drawn the long way round the world.
 */
export function unwrapLongitudes(points: readonly Position[]): Position[] {
  const result: Position[] = [];
  let previous: number | null = null;
  for (const [lon, lat] of points) {
    let unwrapped = lon;
    if (previous !== null) {
      while (unwrapped - previous > 180) unwrapped -= 360;
      while (unwrapped - previous < -180) unwrapped += 360;
    }
    result.push([unwrapped, lat]);
    previous = unwrapped;
  }
  return result;
}

/** [west, south, east, north]; east may exceed 180 when the box crosses the meridian. */
export type Bounds = [number, number, number, number];

/**
 * Bounds of a set of positions, crossing the meridian when that gives the narrower box
 * (the supplied zones lie on both sides of 180°).
 */
export function boundsOf(positions: readonly Position[]): Bounds | null {
  if (positions.length === 0) {
    return null;
  }
  let south = Infinity;
  let north = -Infinity;
  let west = Infinity;
  let east = -Infinity;
  let westShifted = Infinity;
  let eastShifted = -Infinity;
  for (const [lon, lat] of positions) {
    south = Math.min(south, lat);
    north = Math.max(north, lat);
    west = Math.min(west, lon);
    east = Math.max(east, lon);
    const shifted = lon < 0 ? lon + 360 : lon;
    westShifted = Math.min(westShifted, shifted);
    eastShifted = Math.max(eastShifted, shifted);
  }
  return eastShifted - westShifted < east - west
    ? [westShifted, south, eastShifted, north]
    : [west, south, east, north];
}

export function zonePositions(zone: ZoneFeature): Position[] {
  return zone.geometry.coordinates.flatMap((polygon) => polygon.flatMap((ring) => ring as Position[]));
}

/** A point to anchor the zone's label: the centre of its largest part's outer ring bounds. */
export function labelPoint(zone: ZoneFeature): Position | null {
  let best: { area: number; bounds: Bounds } | null = null;
  for (const polygon of zone.geometry.coordinates) {
    const outer = polygon[0];
    if (!outer) continue;
    const bounds = boundsOf(outer as Position[]);
    if (!bounds) continue;
    const area = (bounds[2] - bounds[0]) * (bounds[3] - bounds[1]);
    if (best === null || area > best.area) {
      best = { area, bounds };
    }
  }
  if (best === null) {
    return null;
  }
  const lon = (best.bounds[0] + best.bounds[2]) / 2;
  return [lon > 180 ? lon - 360 : lon, (best.bounds[1] + best.bounds[3]) / 2];
}
