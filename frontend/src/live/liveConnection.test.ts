// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { configureApi } from '../api/client';
import type { LiveAlert, LiveAsset } from '../api/types';
import { LiveConnection } from './liveConnection';
import { VersionedStore } from './versionedStore';

const asset = (id: string, version: number, lat = 1): LiveAsset => ({
  assetId: id,
  reportId: `${id}-r${version}`,
  observedAt: '2026-11-02T06:00:00.000Z',
  lat,
  lon: 170,
  zoneIds: [],
  version,
});

const alert = (id: string, version: number, status: LiveAlert['status'] = 'OPEN'): LiveAlert => ({
  alertId: id,
  assetId: 'AST-1',
  zoneId: 'Z-01',
  status,
  openedAt: '2026-11-02T06:00:00.000Z',
  triggerReportId: 'r1',
  resolvedAt: status === 'RESOLVED' ? '2026-11-02T06:10:00.000Z' : null,
  version,
});

function deferred(): { promise: Promise<void>; resolve: () => void } {
  let resolve = (): void => undefined;
  const promise = new Promise<void>((r) => {
    resolve = r;
  });
  return { promise, resolve };
}

/** Plays the backend: one SSE stream per connection plus the two snapshot endpoints. */
class FakeServer {
  streams: ReadableStreamDefaultController<Uint8Array>[] = [];
  streamRequests: RequestInit[] = [];
  snapshotAssets: LiveAsset[] = [];
  snapshotAlerts: LiveAlert[] = [];
  streamStatus = 200;
  gate: Promise<void> = Promise.resolve();
  private readonly encoder = new TextEncoder();

  fetch = async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    if (url.startsWith('/api/v1/live/stream')) {
      this.streamRequests.push(init ?? {});
      if (this.streamStatus !== 200) {
        return new Response('{"code":"UNAUTHENTICATED","status":401,"title":"x"}', { status: this.streamStatus });
      }
      let controller!: ReadableStreamDefaultController<Uint8Array>;
      const body = new ReadableStream<Uint8Array>({
        start: (c) => {
          controller = c;
        },
      });
      init?.signal?.addEventListener('abort', () => {
        try {
          controller.error(init.signal?.reason);
        } catch {
          // already closed
        }
      });
      this.streams.push(controller);
      return new Response(body, { status: 200, headers: { 'Content-Type': 'text/event-stream' } });
    }
    await this.gate;
    const items = url.startsWith('/api/v1/live/assets') ? this.snapshotAssets : this.snapshotAlerts;
    return new Response(JSON.stringify({ items, nextCursor: null }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    });
  };

  send(event: string, data: unknown): void {
    const stream = this.streams[this.streams.length - 1];
    stream?.enqueue(this.encoder.encode(`event:${event}\ndata:${JSON.stringify(data)}\n\n`));
  }

  hello(heartbeatSec = 15): void {
    this.send('hello', { instance: 'backend-1', serverTime: '2026-11-02T06:00:00.000Z', heartbeatSec });
  }

  dropConnection(): void {
    this.streams[this.streams.length - 1]?.close();
  }
}

describe('LiveConnection', () => {
  let server: FakeServer;
  let assets: VersionedStore<LiveAsset>;
  let alerts: VersionedStore<LiveAlert>;
  let announced: LiveAlert[][];
  let unauthorized: number;
  let connection: LiveConnection;

  beforeEach(() => {
    server = new FakeServer();
    vi.stubGlobal('fetch', server.fetch);
    unauthorized = 0;
    configureApi({ token: () => 'test-token', onUnauthorized: () => unauthorized++ });
    assets = new VersionedStore<LiveAsset>((a) => a.assetId);
    alerts = new VersionedStore<LiveAlert>((a) => a.alertId);
    announced = [];
    connection = new LiveConnection({
      assets,
      alerts,
      onNewAlerts: (list) => announced.push(list),
      backoffMs: () => 5,
    });
  });

  afterEach(() => {
    connection.stop();
    vi.unstubAllGlobals();
  });

  it('opens the stream with the bearer token, then merges snapshot and held events by version', async () => {
    const gate = deferred();
    server.gate = gate.promise;
    server.snapshotAssets = [asset('A', 3), asset('B', 1)];
    server.snapshotAlerts = [alert('1', 2)];
    connection.start();
    await vi.waitFor(() => expect(server.streams).toHaveLength(1));
    expect(new Headers(server.streamRequests[0]?.headers).get('Authorization')).toBe('Bearer test-token');

    server.hello();
    server.send('assets', [asset('A', 5, 9)]); // newer than the snapshot, arrives before it
    await vi.waitFor(() => expect(connection.state.status).toBe('connecting'));
    gate.resolve();

    await vi.waitFor(() => expect(connection.state.status).toBe('live'));
    expect(assets.get('A')?.version).toBe(5);
    expect(assets.get('A')?.lat).toBe(9);
    expect(assets.get('B')).toBeDefined();
    expect(alerts.get('1')?.status).toBe('OPEN');
    expect(announced).toEqual([]); // the first load is not "new"
    expect(connection.state.instance).toBe('backend-1');

    server.send('alerts', [alert('2', 10)]);
    await vi.waitFor(() => expect(announced).toHaveLength(1));
    expect(announced[0]?.map((a) => a.alertId)).toEqual(['2']);

    server.send('alerts', [alert('2', 9, 'CLAIMED')]); // older than what is held
    server.send('assets', [asset('B', 2)]);
    await vi.waitFor(() => expect(assets.get('B')?.version).toBe(2));
    expect(alerts.get('2')?.status).toBe('OPEN');
  });

  it('after a lost connection, resyncs to the server state without a reload', async () => {
    server.snapshotAssets = [asset('A', 1)];
    server.snapshotAlerts = [alert('1', 2), alert('2', 3)];
    connection.start();
    await vi.waitFor(() => expect(server.streams).toHaveLength(1));
    server.hello();
    await vi.waitFor(() => expect(connection.state.status).toBe('live'));
    server.send('alerts', [alert('3', 4, 'RESOLVED')]);
    await vi.waitFor(() => expect(alerts.has('3')).toBe(true));

    // The network goes away; during the gap alert 1 is resolved and alert 4 is opened.
    const gate = deferred();
    server.gate = gate.promise;
    server.snapshotAssets = [asset('A', 8, 5)];
    server.snapshotAlerts = [alert('2', 3), alert('4', 7)];
    server.dropConnection();
    await vi.waitFor(() => expect(connection.state.status).toBe('interrupted'));
    const stoppedAt = connection.state.since;

    await vi.waitFor(() => expect(server.streams).toHaveLength(2));
    server.hello();
    await vi.waitFor(() => expect(connection.state.status).toBe('syncing'));
    expect(connection.state.since).toBe(stoppedAt); // still "stopped at", not "now"
    gate.resolve();

    await vi.waitFor(() => expect(connection.state.status).toBe('live'));
    expect(assets.get('A')?.lat).toBe(5);
    expect(alerts.has('1')).toBe(false); // resolved during the gap
    expect(alerts.get('2')?.status).toBe('OPEN');
    expect(alerts.get('3')?.status).toBe('RESOLVED'); // resolved ones seen earlier stay
    expect(announced.flat().map((a) => a.alertId)).toEqual(['4']);
  });

  it('treats a silent stream as lost and reconnects', async () => {
    connection.start();
    await vi.waitFor(() => expect(server.streams).toHaveLength(1));
    server.hello(0.25); // quiet limit: 2 x 0.25 s + 2 s
    await vi.waitFor(() => expect(connection.state.status).toBe('live'));
    await vi.waitFor(() => expect(server.streams).toHaveLength(2), { timeout: 6000 });
  }, 10_000);

  it('signs out on 401 and stops trying', async () => {
    server.streamStatus = 401;
    connection.start();
    await vi.waitFor(() => expect(unauthorized).toBe(1));
    await new Promise((r) => setTimeout(r, 50));
    expect(server.streamRequests).toHaveLength(1);
  });

  it('a stop and immediate restart leaves exactly one connection loop', async () => {
    connection.start();
    connection.stop();
    connection.start();
    await vi.waitFor(() => expect(server.streams.length).toBeGreaterThan(0));
    server.hello();
    await vi.waitFor(() => expect(connection.state.status).toBe('live'));
    await new Promise((r) => setTimeout(r, 100));
    // the first loop's stream was aborted and not retried
    expect(server.streams.length).toBeLessThanOrEqual(2);
    const before = server.streams.length;
    await new Promise((r) => setTimeout(r, 100));
    expect(server.streams.length).toBe(before);
  });
});
