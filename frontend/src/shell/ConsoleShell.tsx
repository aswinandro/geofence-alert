import { useCallback, useEffect, useMemo, useRef, useState } from 'react';

import { api } from '../api/client';
import type { LiveAlert, LiveAsset, SourceType, User, ZoneCollection, ZoneFeature } from '../api/types';
import { AlertPanel } from '../alerts/AlertPanel';
import { AssetDetail } from '../assets/AssetDetail';
import { useAssetTrack } from '../assets/useAssetTrack';
import { sessionStore } from '../auth/session';
import { AlertAnnouncer } from '../live/announcer';
import { useExternal, useNow } from '../live/hooks';
import { LiveConnection } from '../live/liveConnection';
import { VersionedStore } from '../live/versionedStore';
import { MapView } from '../map/MapView';
import type { Position } from '../map/geo';
import { longTaskStats } from '../perf/longTasks';
import { ZoneMembership } from '../zones/ZoneMembership';
import { ConnectionBanner, ConnectionPill } from './ConnectionStatus';

type Tab = 'alerts' | 'zones';

/**
 * Where state lives:
 * - server state that changes all the time (positions, alerts): VersionedStores outside React,
 *   one set per signed-in session, fed only by LiveConnection;
 * - zones: loaded once, plain React state (they do not change at run time);
 * - UI state (selection, tab, forms): React state in the component that owns it;
 * - the session: sessionStore.
 */
export function ConsoleShell({ user }: { user: User }) {
  const stores = useMemo(
    () => ({
      assets: new VersionedStore<LiveAsset>((a) => a.assetId),
      alerts: new VersionedStore<LiveAlert>((a) => a.alertId),
    }),
    [],
  );
  const [announcement, setAnnouncement] = useState('');
  const [zones, setZones] = useState<ZoneFeature[]>([]);
  const [zoneError, setZoneError] = useState<string | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [focusSeq, setFocusSeq] = useState(0);
  const [trackSeq, setTrackSeq] = useState(0);
  const [trackSourceType, setTrackSourceType] = useState<SourceType | null>(null);
  const [tab, setTab] = useState<Tab>('alerts');

  const zonesById = useMemo(() => new Map(zones.map((z) => [z.id, z])), [zones]);
  // The announcer is created once; it reads zone names through this ref.
  const zonesByIdRef = useRef(zonesById);
  zonesByIdRef.current = zonesById;

  const connection = useMemo(() => {
    const announcer = new AlertAnnouncer(
      (text) => setAnnouncement(text),
      (a) => `asset ${a.assetId} entered ${zonesByIdRef.current.get(a.zoneId)?.properties.name ?? a.zoneId}`,
    );
    const link = new LiveConnection({ ...stores, onNewAlerts: (list) => announcer.add(list) });
    return { link, announcer };
  }, [stores]);

  const link = useExternal(
    useCallback((l: () => void) => connection.link.subscribe(l), [connection]),
    useCallback(() => connection.link.state, [connection]),
  );

  useEffect(() => {
    const { link: live, announcer } = connection;
    live.start();
    const online = (): void => live.reconnectNow();
    const offline = (): void => live.markOffline();
    window.addEventListener('online', online);
    window.addEventListener('offline', offline);
    return () => {
      window.removeEventListener('online', online);
      window.removeEventListener('offline', offline);
      live.stop();
      announcer.dispose();
    };
  }, [connection]);

  useEffect(() => {
    const controller = new AbortController();
    const load = (attempt: number): void => {
      api<ZoneCollection>('/api/v1/zones', { signal: controller.signal })
        .then((fc) => {
          setZones(fc.features);
          setZoneError(null);
        })
        .catch(() => {
          if (controller.signal.aborted) return;
          setZoneError('Zones could not be loaded; retrying.');
          setTimeout(() => load(attempt + 1), Math.min(1000 * 2 ** attempt, 10_000));
        });
    };
    load(0);
    return () => controller.abort();
  }, []);

  // Sign out when the token expires.
  useEffect(() => {
    const session = sessionStore.session;
    if (!session) return undefined;
    const timer = setTimeout(
      () => sessionStore.end('Your session has expired. Please sign in again.'),
      Math.max(0, session.expiresAt - Date.now()),
    );
    return () => clearTimeout(timer);
  }, []);

  const track = useAssetTrack(selected, stores.assets, trackSeq, trackSourceType);
  const trackPositions = useMemo<Position[] | null>(
    () => (selected ? track.points.map((p): Position => [p.lon, p.lat]) : null),
    [selected, track.points],
  );

  const showAsset = useCallback((assetId: string) => {
    setSelected(assetId);
    setFocusSeq((n) => n + 1);
  }, []);

  const perf = useMemo(() => new URLSearchParams(window.location.search).has('perf'), []);

  return (
    <div className="shell">
      <a className="skip-link" href="#alert-panel-title" onClick={(e) => {
        e.preventDefault();
        setTab('alerts');
        requestAnimationFrame(() => document.getElementById('alert-panel-title')?.focus());
      }}>
        Skip to alerts
      </a>
      <header className="topbar">
        <h1 className="topbar__title">Geofence Alert Console</h1>
        <ConnectionPill state={link} />
        <span className="topbar__user">
          Signed in as <strong>{user.username}</strong> ({user.role.toLowerCase()})
        </span>
        <button type="button" className="button" onClick={() => sessionStore.signOut()}>
          Sign out
        </button>
      </header>
      <ConnectionBanner state={link} />
      {zoneError ? <div className="banner banner--interrupted">{zoneError}</div> : null}
      <p className="sr-only" role="status" aria-live="polite">
        {announcement}
      </p>
      <main className="workspace">
        <div className="map-area">
          <MapView
            assets={stores.assets}
            alerts={stores.alerts}
            zones={zones}
            selectedAssetId={selected}
            focusSeq={focusSeq}
            track={trackPositions}
            onSelectAsset={setSelected}
          />
          <Legend />
          {selected ? (
            <AssetDetail
              assetId={selected}
              assets={stores.assets}
              alerts={stores.alerts}
              zonesById={zonesById}
              track={track}
              onReloadTrack={() => setTrackSeq((n) => n + 1)}
              trackSourceType={trackSourceType}
              onTrackSourceTypeChange={setTrackSourceType}
              onClose={() => setSelected(null)}
            />
          ) : null}
          {perf ? <PerfCounter /> : null}
        </div>
        <aside className="sidebar" aria-label="Alerts and zones">
          <div className="tabs" role="tablist" aria-label="Side panel">
            <TabButton id="alerts" current={tab} onSelect={setTab}>
              Alerts
            </TabButton>
            <TabButton id="zones" current={tab} onSelect={setTab}>
              Zones and assets
            </TabButton>
          </div>
          <div role="tabpanel" id="panel-alerts" aria-labelledby="tab-alerts" hidden={tab !== 'alerts'}>
            <AlertPanel alerts={stores.alerts} user={user} zonesById={zonesById} onShowAsset={showAsset} />
          </div>
          <div role="tabpanel" id="panel-zones" aria-labelledby="tab-zones" hidden={tab !== 'zones'}>
            {tab === 'zones' ? (
              <ZoneMembership assets={stores.assets} alerts={stores.alerts} zones={zones} onShowAsset={showAsset} />
            ) : null}
          </div>
        </aside>
      </main>
    </div>
  );
}

function TabButton({ id, current, onSelect, children }: { id: Tab; current: Tab; onSelect: (t: Tab) => void; children: string }) {
  const tabs: Tab[] = ['alerts', 'zones'];
  return (
    <button
      type="button"
      role="tab"
      id={`tab-${id}`}
      aria-controls={`panel-${id}`}
      aria-selected={current === id}
      tabIndex={current === id ? 0 : -1}
      className="tab"
      onClick={() => onSelect(id)}
      onKeyDown={(e) => {
        if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
          const next = tabs[(tabs.indexOf(id) + (e.key === 'ArrowRight' ? 1 : tabs.length - 1)) % tabs.length] ?? id;
          onSelect(next);
          document.getElementById(`tab-${next}`)?.focus();
        }
      }}
    >
      {children}
    </button>
  );
}

function Legend() {
  return (
    <div className="legend" aria-hidden="true">
      <span><i className="legend__swatch legend__swatch--restricted" /> Restricted zone</span>
      <span><i className="legend__swatch legend__swatch--advisory" /> Advisory zone</span>
      <span><i className="legend__arrow" /> Asset (points to heading)</span>
      <span><i className="legend__arrow legend__arrow--alert" /> Asset with an active alert</span>
    </div>
  );
}

function PerfCounter() {
  useNow(1000);
  const s = longTaskStats();
  return (
    <div className="perf" aria-hidden="true">
      long tasks: {s.count} · over 200 ms: {s.over200} · max: {Math.round(s.maxMs)} ms
    </div>
  );
}

