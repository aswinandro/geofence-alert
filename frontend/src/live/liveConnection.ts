import { allPages, authHeaders, newRequestId, reportUnauthorized } from '../api/client';
import { SseParser } from '../api/sse';
import type { Hello, LiveAlert, LiveAsset } from '../api/types';
import type { VersionedStore } from './versionedStore';

/**
 * connecting   first connection of the session, nothing shown yet
 * syncing      stream open, loading the snapshot
 * live         every committed change is arriving
 * interrupted  connection lost; what is shown is as of `since`, retrying
 */
export type LinkStatus = 'connecting' | 'syncing' | 'live' | 'interrupted';

export interface LinkState {
  status: LinkStatus;
  /** When the current status began (epoch ms). For `interrupted`: when updates stopped. */
  since: number;
  /** Backend instance serving the stream. */
  instance: string | null;
  lastError: string | null;
  nextRetryAt: number | null;
}

export interface LiveConnectionOptions {
  assets: VersionedStore<LiveAsset>;
  alerts: VersionedStore<LiveAlert>;
  /** Alerts that appeared while the console was running (not those of the first load). */
  onNewAlerts: (alerts: LiveAlert[]) => void;
  fetchImpl?: typeof fetch;
  now?: () => number;
  /** Wait before the n-th retry (n from 1). */
  backoffMs?: (attempt: number) => number;
  /** Resolved alerts kept for the "resolved this session" list. */
  maxResolved?: number;
}

const STREAM = '/api/v1/live/stream';
const SNAPSHOT_ASSETS = '/api/v1/live/assets?limit=5000';
const SNAPSHOT_ALERTS = '/api/v1/live/alerts?limit=5000';

function defaultBackoff(attempt: number): number {
  const base = Math.min(1000 * 2 ** (attempt - 1), 10_000);
  return base * (0.8 + Math.random() * 0.4);
}

function message(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

/**
 * Keeps the stores equal to the server's state.
 *
 * Order on every (re)connect: open the stream first, then load the snapshot. Stream events that
 * arrive while the snapshot loads are held and applied after it. Every item carries a version, so
 * overlap between the two is harmless and nothing that changed after the snapshot read can be
 * missed. After a network loss of any length the console is therefore correct again as soon as one
 * connection succeeds, without a page reload.
 *
 * Silence is treated as a lost connection: the server sends a keep-alive every `heartbeatSec`, and a
 * stream quiet for two of those is dropped and reopened (a dead TCP connection can stay "open").
 */
export class LiveConnection {
  private readonly fetchImpl: typeof fetch;
  private readonly now: () => number;
  private readonly backoffMs: (attempt: number) => number;
  private readonly maxResolved: number;
  private readonly listeners = new Set<() => void>();
  private stateValue: LinkState;
  private stopped = true;
  /** Bumped by every start and stop, so a loop from an earlier start ends even if restarted at once. */
  private generation = 0;
  private controller: AbortController | null = null;
  private wake: (() => void) | null = null;
  private firstSyncDone = false;
  private sessionReachedLive = false;

  constructor(private readonly options: LiveConnectionOptions) {
    this.fetchImpl = options.fetchImpl ?? ((input, init) => fetch(input, init));
    this.now = options.now ?? Date.now;
    this.backoffMs = options.backoffMs ?? defaultBackoff;
    this.maxResolved = options.maxResolved ?? 500;
    this.stateValue = { status: 'connecting', since: this.now(), instance: null, lastError: null, nextRetryAt: null };
  }

  get state(): LinkState {
    return this.stateValue;
  }

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  start(): void {
    if (!this.stopped) {
      return;
    }
    this.stopped = false;
    void this.run(++this.generation);
  }

  stop(): void {
    this.stopped = true;
    this.generation++;
    this.controller?.abort();
    this.wake?.();
  }

  /** Drops the current attempt or wait and connects now (for example when the browser is back online). */
  reconnectNow(): void {
    if (this.wake) {
      this.wake();
    } else {
      this.controller?.abort();
    }
  }

  /** Marks the link as interrupted at once (for example when the browser reports it is offline). */
  markOffline(): void {
    this.controller?.abort();
  }

  private setState(patch: Partial<LinkState>): void {
    this.stateValue = { ...this.stateValue, ...patch };
    for (const listener of this.listeners) {
      listener();
    }
  }

  /**
   * `since` of an interruption is when updates stopped: it survives the retries and the
   * re-sync, and only reaching `live` again resets it.
   */
  private sinceFor(status: LinkStatus): number {
    const current = this.stateValue;
    return current.status === 'live' || status === 'live' ? this.now() : current.since;
  }

  private async run(generation: number): Promise<void> {
    const current = (): boolean => generation === this.generation && !this.stopped;
    let attempt = 0;
    while (current()) {
      this.sessionReachedLive = false;
      try {
        await this.session();
      } catch (e) {
        if (current()) {
          this.setState({ lastError: message(e) });
        }
      }
      if (!current()) {
        return;
      }
      attempt = this.sessionReachedLive ? 1 : attempt + 1;
      const wait = this.backoffMs(attempt);
      const status: LinkStatus = this.firstSyncDone ? 'interrupted' : 'connecting';
      this.setState({ status, since: this.sinceFor(status), nextRetryAt: this.now() + wait });
      await this.sleep(wait);
    }
  }

  private sleep(ms: number): Promise<void> {
    return new Promise((resolve) => {
      const done = (): void => {
        clearTimeout(timer);
        this.wake = null;
        resolve();
      };
      const timer = setTimeout(done, ms);
      this.wake = done;
    });
  }

  /** One connection, until it fails (it always ends by throwing, or returns on 401). */
  private async session(): Promise<void> {
    const controller = new AbortController();
    this.controller = controller;
    let lastActivity = this.now();
    let quietLimitMs = 30_000;
    const watchdog = setInterval(() => {
      if (this.now() - lastActivity > quietLimitMs) {
        controller.abort(new Error('no data from the server'));
      }
    }, 1000);

    try {
      const response = await this.fetchImpl(STREAM, {
        headers: { ...authHeaders(), Accept: 'text/event-stream', 'X-Request-Id': newRequestId() },
        cache: 'no-store',
        signal: controller.signal,
      });
      if (response.status === 401) {
        this.stopped = true;
        reportUnauthorized();
        return;
      }
      if (!response.ok || response.body === null) {
        throw new Error(`live stream refused (HTTP ${response.status})`);
      }
      const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
      const parser = new SseParser();
      // While the snapshot loads (`holding`), stream events wait here.
      const held: { assets: LiveAsset[][]; alerts: LiveAlert[][] } = { assets: [], alerts: [] };
      let holding = true;

      for (;;) {
        const { value, done } = await reader.read();
        if (done) {
          throw new Error('live stream ended');
        }
        lastActivity = this.now();
        for (const event of parser.push(value)) {
          if (event.event === 'hello') {
            const hello = JSON.parse(event.data) as Hello;
            quietLimitMs = hello.heartbeatSec * 2000 + 2000;
            this.setState({
              status: this.firstSyncDone ? 'syncing' : 'connecting',
              since: this.sinceFor('syncing'),
              instance: hello.instance,
              nextRetryAt: null,
            });
            this.loadSnapshot(controller.signal)
              .then(({ assets, alerts }) => {
                if (controller.signal.aborted) {
                  return;
                }
                this.applySnapshot(assets, alerts, held.assets.flat(), held.alerts.flat());
                holding = false;
                held.assets = [];
                held.alerts = [];
                this.sessionReachedLive = true;
                this.setState({ status: 'live', since: this.sinceFor('live'), lastError: null });
              })
              .catch((e: unknown) => controller.abort(e));
          } else if (event.event === 'assets') {
            const list = JSON.parse(event.data) as LiveAsset[];
            if (holding) {
              held.assets.push(list);
            } else {
              this.options.assets.upsert(list);
            }
          } else if (event.event === 'alerts') {
            const list = JSON.parse(event.data) as LiveAlert[];
            if (holding) {
              held.alerts.push(list);
            } else {
              this.applyAlerts(list);
            }
          }
        }
      }
    } catch (e) {
      if (controller.signal.aborted && controller.signal.reason instanceof Error) {
        throw controller.signal.reason;
      }
      throw e;
    } finally {
      clearInterval(watchdog);
      controller.abort();
      if (this.controller === controller) {
        this.controller = null;
      }
    }
  }

  private async loadSnapshot(signal: AbortSignal): Promise<{ assets: LiveAsset[]; alerts: LiveAlert[] }> {
    const [assets, alerts] = await Promise.all([
      allPages<LiveAsset>(SNAPSHOT_ASSETS, signal),
      allPages<LiveAlert>(SNAPSHOT_ALERTS, signal),
    ]);
    return { assets, alerts };
  }

  private applySnapshot(assets: LiveAsset[], alerts: LiveAlert[], heldAssets: LiveAsset[], heldAlerts: LiveAlert[]): void {
    const { assets: assetStore, alerts: alertStore } = this.options;
    assetStore.batch(() => {
      assetStore.replaceAll(assets);
      assetStore.upsert(heldAssets);
    });
    const knownBefore = new Set([...alertStore.values()].map((a) => a.alertId));
    let fresh: LiveAlert[] = [];
    alertStore.batch(() => {
      // The snapshot holds the active alerts. Resolved ones seen earlier stay (RESOLVED is final);
      // an active one missing from the snapshot was resolved during the gap and is dropped.
      alertStore.replaceAll(alerts, (held) => held.status === 'RESOLVED');
      alertStore.upsert(heldAlerts);
      fresh = [...alertStore.values()].filter((a) => a.status !== 'RESOLVED' && !knownBefore.has(a.alertId));
      this.pruneResolved();
    });
    if (this.firstSyncDone) {
      this.options.onNewAlerts(fresh);
    }
    this.firstSyncDone = true;
  }

  private applyAlerts(list: LiveAlert[]): void {
    const store = this.options.alerts;
    const fresh = list.filter((a) => a.status !== 'RESOLVED' && !store.has(a.alertId));
    store.batch(() => {
      store.upsert(list);
      this.pruneResolved();
    });
    if (fresh.length > 0) {
      this.options.onNewAlerts(fresh);
    }
  }

  private pruneResolved(): void {
    const store = this.options.alerts;
    const resolved = [...store.values()].filter((a) => a.status === 'RESOLVED');
    if (resolved.length > this.maxResolved) {
      resolved.sort((a, b) => (a.resolvedAt ?? '').localeCompare(b.resolvedAt ?? ''));
      store.remove(resolved.slice(0, resolved.length - this.maxResolved).map((a) => a.alertId));
    }
  }
}

