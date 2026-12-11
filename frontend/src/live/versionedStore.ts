/**
 * A keyed collection where each item carries a change version. An update is applied only if it is
 * newer than what is held, so the snapshot and the stream can overlap or arrive in any order and
 * the store never goes backwards.
 *
 * Lives outside React on purpose: thousands of position updates per second must not each become a
 * React state change. Views subscribe and re-render at their own pace (see useStoreRevision).
 */
export class VersionedStore<T extends { version: number }> {
  private readonly items = new Map<string, T>();
  private readonly listeners = new Set<() => void>();
  private revisionValue = 0;
  private batchDepth = 0;
  private changedInBatch = false;

  constructor(private readonly keyOf: (item: T) => string) {}

  get revision(): number {
    return this.revisionValue;
  }

  get size(): number {
    return this.items.size;
  }

  get(key: string): T | undefined {
    return this.items.get(key);
  }

  has(key: string): boolean {
    return this.items.has(key);
  }

  values(): IterableIterator<T> {
    return this.items.values();
  }

  /** Applies the items that are newer than the held ones; returns those applied. */
  upsert(list: readonly T[]): T[] {
    const applied: T[] = [];
    for (const item of list) {
      const key = this.keyOf(item);
      const held = this.items.get(key);
      if (held === undefined || held.version < item.version) {
        this.items.set(key, item);
        applied.push(item);
      }
    }
    if (applied.length > 0) {
      this.changed();
    }
    return applied;
  }

  /** Replaces the content with a snapshot, keeping the held items that `keep` selects. */
  replaceAll(snapshot: readonly T[], keep: (held: T) => boolean = () => false): void {
    const kept = [...this.items.values()].filter(keep);
    this.items.clear();
    for (const item of kept) {
      this.items.set(this.keyOf(item), item);
    }
    for (const item of snapshot) {
      const key = this.keyOf(item);
      const held = this.items.get(key);
      if (held === undefined || held.version < item.version) {
        this.items.set(key, item);
      }
    }
    this.changed();
  }

  remove(keys: Iterable<string>): void {
    let removed = false;
    for (const key of keys) {
      removed = this.items.delete(key) || removed;
    }
    if (removed) {
      this.changed();
    }
  }

  clear(): void {
    if (this.items.size > 0) {
      this.items.clear();
      this.changed();
    }
  }

  /** Runs several changes and notifies once. */
  batch(work: () => void): void {
    this.batchDepth++;
    try {
      work();
    } finally {
      this.batchDepth--;
      if (this.batchDepth === 0 && this.changedInBatch) {
        this.changedInBatch = false;
        this.notify();
      }
    }
  }

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  private changed(): void {
    this.revisionValue++;
    if (this.batchDepth > 0) {
      this.changedInBatch = true;
    } else {
      this.notify();
    }
  }

  private notify(): void {
    for (const listener of this.listeners) {
      listener();
    }
  }
}
