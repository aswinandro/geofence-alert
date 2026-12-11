import { useEffect, useRef } from 'react';

import type { LiveAlert, LiveAsset, ZoneFeature } from '../api/types';
import { useStoreRevision } from '../live/hooks';
import type { VersionedStore } from '../live/versionedStore';
import { formatCoordinate, formatNumber, formatUtc } from '../util/format';
import { TRACK_WINDOW_MS, type TrackState } from './useAssetTrack';

export interface AssetDetailProps {
  assetId: string;
  assets: VersionedStore<LiveAsset>;
  alerts: VersionedStore<LiveAlert>;
  zonesById: Map<string, ZoneFeature>;
  track: TrackState;
  onReloadTrack: () => void;
  onClose: () => void;
}

/** The selected asset: its latest report, the zones it is in, its active alerts and its recent track. */
export function AssetDetail({ assetId, assets, alerts, zonesById, track, onReloadTrack, onClose }: AssetDetailProps) {
  useStoreRevision(assets, 500);
  useStoreRevision(alerts, 500);
  const headingRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    headingRef.current?.focus();
  }, [assetId]);

  const asset = assets.get(assetId);
  const active = [...alerts.values()].filter((a) => a.assetId === assetId && a.status !== 'RESOLVED');

  return (
    <section className="asset-detail" aria-labelledby="asset-detail-title">
      <header className="asset-detail__header">
        <h2 id="asset-detail-title" ref={headingRef} tabIndex={-1}>
          Asset {assetId}
        </h2>
        <button type="button" className="button button--quiet" onClick={onClose} aria-label={`Close details of asset ${assetId}`}>
          Close
        </button>
      </header>
      {asset ? (
        <dl className="facts">
          <dt>Latest report</dt>
          <dd>
            <code>{asset.reportId}</code>
          </dd>
          <dt>Observed</dt>
          <dd>{formatUtc(asset.observedAt)}</dd>
          <dt>Position</dt>
          <dd>
            {formatCoordinate(asset.lat, 'N', 'S')}, {formatCoordinate(asset.lon, 'E', 'W')}
          </dd>
          <dt>Speed</dt>
          <dd>{formatNumber(asset.speedKn, 'kn')}</dd>
          <dt>Heading</dt>
          <dd>{formatNumber(asset.headingDeg, '°')}</dd>
          <dt>Kind</dt>
          <dd>{asset.kind ?? '—'}</dd>
          <dt>Source</dt>
          <dd>{asset.source ?? '—'}</dd>
          <dt>Inside zones</dt>
          <dd>
            {asset.zoneIds.length === 0
              ? 'none'
              : asset.zoneIds
                  .map((id) => {
                    const zone = zonesById.get(id);
                    return zone ? `${zone.properties.name} (${zone.properties.class.toLowerCase()})` : id;
                  })
                  .join(', ')}
          </dd>
          <dt>Active alerts</dt>
          <dd>{active.length === 0 ? 'none' : active.map((a) => `#${a.alertId} ${a.status.toLowerCase()}`).join(', ')}</dd>
        </dl>
      ) : (
        <p>No position is known for this asset.</p>
      )}
      <p className="asset-detail__track" aria-live="polite">
        {track.loading
          ? 'Loading recent track…'
          : track.error
            ? `Track: ${track.error}`
            : `Recent track: ${track.points.length} reports in the last ${TRACK_WINDOW_MS / 60000} min of event time${
                track.truncated ? ' (first 500 shown)' : ''
              }.`}{' '}
        <button type="button" className="button button--link" onClick={onReloadTrack}>
          Reload track
        </button>
      </p>
    </section>
  );
}
