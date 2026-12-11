import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import type { LiveAlert } from '../api/types';
import { AlertAnnouncer } from './announcer';

const alert = (id: string): LiveAlert => ({
  alertId: id,
  assetId: `AST-${id}`,
  zoneId: 'Z-01',
  status: 'OPEN',
  openedAt: '2026-11-02T06:00:00.000Z',
  triggerReportId: 'r',
  version: 1,
});

describe('AlertAnnouncer', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  it('announces a single alert at once', () => {
    const say = vi.fn();
    const a = new AlertAnnouncer(say, (x) => `asset ${x.assetId} entered Alpha`, 10_000, () => Date.now());
    a.add([alert('1')]);
    expect(say).toHaveBeenCalledWith('New alert: asset AST-1 entered Alpha.');
  });

  it('summarises a burst into one announcement per interval', () => {
    const say = vi.fn();
    const a = new AlertAnnouncer(say, (x) => `asset ${x.assetId}`, 10_000, () => Date.now());
    a.add([alert('1')]);
    for (let i = 2; i <= 30; i++) {
      vi.advanceTimersByTime(100);
      a.add([alert(String(i))]);
    }
    expect(say).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(10_000);
    expect(say).toHaveBeenCalledTimes(2);
    expect(say).toHaveBeenLastCalledWith('29 new alerts. Latest: asset AST-30.');
  });
});
