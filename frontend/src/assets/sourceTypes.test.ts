import { describe, expect, it } from 'vitest';

import type { TrackPoint } from '../api/types';
import { matchingPoints, parseSourceType, sourceTypeSummary } from './sourceTypes';

const point = (reportId: string, sourceType?: TrackPoint['sourceType']): TrackPoint => ({
  reportId,
  observedAt: '2026-11-02T06:00:00.000Z',
  lat: 1,
  lon: 2,
  ...(sourceType ? { sourceType } : {}),
});

describe('source types', () => {
  it('accepts only the four API values', () => {
    expect(parseSourceType('GROUND')).toBe('GROUND');
    expect(parseSourceType('ground')).toBeNull();
    expect(parseSourceType('')).toBeNull();
  });

  it('keeps only points of the filtered type, dropping points from a 1.0.0 server', () => {
    const points = [point('a', 'SATELLITE'), point('b', 'GROUND'), point('c')];
    expect(matchingPoints(points, null)).toHaveLength(3);
    expect(matchingPoints(points, 'GROUND').map((p) => p.reportId)).toEqual(['b']);
  });

  it('summarises in a fixed order and names points without a type', () => {
    const points = [point('a', 'MOBILE'), point('b', 'SATELLITE'), point('c', 'SATELLITE'), point('d')];
    expect(sourceTypeSummary(points)).toBe('Satellite 2, Mobile 1, not reported 1');
    expect(sourceTypeSummary([])).toBe('');
  });
});
