/**
 * Records main-thread tasks longer than 50 ms (the browser's Long Tasks API), as evidence for the
 * "no task longer than 200 ms" target. Open the console with ?perf to see the counters on screen;
 * window.__longTasks holds the same numbers for scripted runs.
 */
export interface LongTaskStats {
  count: number;
  over200: number;
  maxMs: number;
  since: number;
}

const stats: LongTaskStats = { count: 0, over200: 0, maxMs: 0, since: Date.now() };

declare global {
  interface Window {
    __longTasks?: LongTaskStats;
  }
}

export function startLongTaskMonitor(): LongTaskStats | null {
  if (typeof PerformanceObserver === 'undefined' || !PerformanceObserver.supportedEntryTypes?.includes('longtask')) {
    return null;
  }
  const observer = new PerformanceObserver((list) => {
    for (const entry of list.getEntries()) {
      stats.count++;
      stats.maxMs = Math.max(stats.maxMs, entry.duration);
      if (entry.duration > 200) stats.over200++;
    }
  });
  observer.observe({ type: 'longtask', buffered: true });
  window.__longTasks = stats;
  return stats;
}

export function longTaskStats(): LongTaskStats {
  return stats;
}
