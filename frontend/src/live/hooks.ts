import { useEffect, useState, useSyncExternalStore } from 'react';

interface Revisioned {
  readonly revision: number;
  subscribe(listener: () => void): () => void;
}

/**
 * The store's revision, updated at most once per `intervalMs`. A component reads the store
 * directly and uses this value as its render trigger and memo key, so a burst of updates costs at
 * most one render per interval however many changes arrive.
 */
export function useStoreRevision(store: Revisioned, intervalMs: number, enabled = true): number {
  const [revision, setRevision] = useState(store.revision);
  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    let timer: ReturnType<typeof setTimeout> | null = null;
    let last = 0;
    const update = (): void => {
      timer = null;
      last = Date.now();
      setRevision(store.revision);
    };
    const unsubscribe = store.subscribe(() => {
      if (timer !== null) {
        return;
      }
      timer = setTimeout(update, Math.max(0, last + intervalMs - Date.now()));
    });
    update();
    return () => {
      unsubscribe();
      if (timer !== null) {
        clearTimeout(timer);
      }
    };
  }, [store, intervalMs, enabled]);
  return revision;
}

/** Subscribes to a store whose snapshot is an immutable value (no throttling). */
export function useExternal<T>(subscribe: (listener: () => void) => () => void, snapshot: () => T): T {
  return useSyncExternalStore(subscribe, snapshot);
}

/** Current time, refreshed every `intervalMs` (for "updates stopped 40 s ago"). */
export function useNow(intervalMs: number): number {
  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [intervalMs]);
  return now;
}
