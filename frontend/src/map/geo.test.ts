import { describe, expect, it } from 'vitest';

import type { ZoneFeature } from '../api/types';
import { boundsOf, unwrapLongitudes, zoneOutlines } from './geo';

describe('meridian handling', () => {
  it('draws a track crossing 180° the short way', () => {
    expect(unwrapLongitudes([[179.8, 10], [-179.9, 10], [-179.7, 11]])).toEqual([
      [179.8, 10],
      [180.1, 10],
      [180.3, 11],
    ]);
  });

  it('takes the narrow box across the meridian, not the one around the world', () => {
    expect(boundsOf([[179, 0], [-179, 1]])).toEqual([179, 0, 181, 1]);
    expect(boundsOf([[10, 0], [20, 1]])).toEqual([10, 0, 20, 1]);
  });

  it('outlines a zone cut at 180° without the cut, and other zones unchanged', () => {
    // Z-08 as stored: two parts that meet on the meridian.
    const hotel: ZoneFeature = {
      type: 'Feature',
      id: 'Z-08',
      properties: { zoneId: 'Z-08', name: 'Hotel Line', class: 'RESTRICTED' },
      geometry: {
        type: 'MultiPolygon',
        coordinates: [
          [[[-180, 35], [-180, 34], [-179.4, 34], [-179.4, 35], [-180, 35]]],
          [[[179.3, 35], [179.3, 34], [180, 34], [180, 35], [179.3, 35]]],
        ],
      },
    };
    const lines = zoneOutlines(hotel);
    const segments = lines.flatMap((line) => line.slice(1).map((b, i) => [line[i], b]));
    expect(segments).toHaveLength(6); // 8 edges, minus the 2 on the meridian
    expect(segments.some(([a, b]) => Math.abs(a![0]) === 180 && a![0] === b![0])).toBe(false);

    const square: ZoneFeature = {
      ...hotel,
      geometry: { type: 'MultiPolygon', coordinates: [[[[10, 0], [11, 0], [11, 1], [10, 1], [10, 0]]]] },
    };
    expect(zoneOutlines(square)).toEqual([[[10, 0], [11, 0], [11, 1], [10, 1], [10, 0]]]);
  });
});
