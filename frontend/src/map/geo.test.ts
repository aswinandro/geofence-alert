import { describe, expect, it } from 'vitest';

import { boundsOf, unwrapLongitudes } from './geo';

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
});
