import { describe, expect, it, vi } from 'vitest';

import { VersionedStore } from './versionedStore';

interface Item {
  id: string;
  value: string;
  version: number;
}

const store = () => new VersionedStore<Item>((i) => i.id);

describe('VersionedStore', () => {
  it('keeps the highest version whatever the arrival order', () => {
    const s = store();
    s.upsert([{ id: 'a', value: 'v5', version: 5 }]);
    const applied = s.upsert([
      { id: 'a', value: 'v3', version: 3 },
      { id: 'a', value: 'v5-again', version: 5 },
    ]);
    expect(applied).toEqual([]);
    expect(s.get('a')?.value).toBe('v5');
    s.upsert([{ id: 'a', value: 'v7', version: 7 }]);
    expect(s.get('a')?.value).toBe('v7');
  });

  it('replaceAll keeps only what `keep` selects, and never goes backwards', () => {
    const s = store();
    s.upsert([
      { id: 'kept', value: 'final', version: 9 },
      { id: 'dropped', value: 'stale', version: 2 },
    ]);
    s.replaceAll([{ id: 'kept', value: 'older', version: 4 }, { id: 'new', value: 'n', version: 1 }], (i) => i.id === 'kept');
    expect(s.get('kept')?.value).toBe('final');
    expect(s.has('dropped')).toBe(false);
    expect(s.get('new')?.value).toBe('n');
  });

  it('notifies once per batch and not at all when nothing changed', () => {
    const s = store();
    const listener = vi.fn();
    s.subscribe(listener);
    s.batch(() => {
      s.upsert([{ id: 'a', value: '1', version: 1 }]);
      s.upsert([{ id: 'b', value: '1', version: 1 }]);
    });
    expect(listener).toHaveBeenCalledTimes(1);
    s.upsert([{ id: 'a', value: 'old', version: 1 }]);
    expect(listener).toHaveBeenCalledTimes(1);
  });
});
