import { describe, expect, it } from 'vitest';

import { formatWaited } from './format';

describe('formatWaited', () => {
  it('reads coarse and never negative', () => {
    expect(formatWaited(-5_000)).toBe('just now'); // browser clock slightly behind the server
    expect(formatWaited(59_000)).toBe('just now');
    expect(formatWaited(4 * 60_000 + 30_000)).toBe('4 min ago');
    expect(formatWaited(125 * 60_000)).toBe('2 h 5 min ago');
    expect(formatWaited(3 * 24 * 3_600_000 + 1)).toBe('3 d ago');
  });
});
