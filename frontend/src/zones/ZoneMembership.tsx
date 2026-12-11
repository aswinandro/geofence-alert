import { useMemo, useState } from 'react';

import type { LiveAlert, LiveAsset, ZoneFeature } from '../api/types';
import { useStoreRevision } from '../live/hooks';
import type { VersionedStore } from '../live/versionedStore';

const SHOW = 50;

export interface ZoneMembershipProps {
  assets: VersionedStore<LiveAsset>;
  alerts: VersionedStore<LiveAlert>;
  zones: ZoneFeature[];
  onShowAsset: (assetId: string) => void;
}

/**
 * Which assets are inside which zone, without the map: the accessible equivalent of the map's
 * zone layer. Membership comes from the server (zoneIds on each position), so it uses the same
 * geometry rules as the alerts. Refreshed at most once a second.
 */
export function ZoneMembership({ assets, alerts, zones, onShowAsset }: ZoneMembershipProps) {
  const revision = useStoreRevision(assets, 1000);
  const alertRevision = useStoreRevision(alerts, 1000);
  const [expanded, setExpanded] = useState<Record<string, number>>({});

  const members = useMemo(() => {
    const byZone = new Map<string, string[]>();
    for (const asset of assets.values()) {
      for (const zoneId of asset.zoneIds) {
        const list = byZone.get(zoneId);
        if (list) list.push(asset.assetId);
        else byZone.set(zoneId, [asset.assetId]);
      }
    }
    for (const list of byZone.values()) list.sort();
    return byZone;
    // revision is the change signal for the store
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [assets, revision]);

  const alerting = useMemo(() => {
    const set = new Set<string>();
    for (const a of alerts.values()) if (a.status !== 'RESOLVED') set.add(`${a.assetId}|${a.zoneId}`);
    return set;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [alerts, alertRevision]);

  const sorted = [...zones].sort(
    (a, b) =>
      (a.properties.class === b.properties.class ? 0 : a.properties.class === 'RESTRICTED' ? -1 : 1) ||
      a.properties.name.localeCompare(b.properties.name),
  );

  return (
    <section className="zones" aria-labelledby="zones-title">
      <h2 id="zones-title">Assets in zones</h2>
      <p className="field-help">{assets.size} assets known. Restricted zones first.</p>
      <ul className="zone-list">
        {sorted.map((zone) => {
          const ids = members.get(zone.id) ?? [];
          const limit = expanded[zone.id] ?? SHOW;
          return (
            <li key={zone.id}>
              <details>
                <summary>
                  <span className="zone-name">{zone.properties.name}</span>{' '}
                  <span className={`badge badge--${zone.properties.class.toLowerCase()}`}>{zone.properties.class.toLowerCase()}</span>{' '}
                  <span className="count">
                    {ids.length} {ids.length === 1 ? 'asset' : 'assets'}
                  </span>
                </summary>
                {ids.length === 0 ? (
                  <p className="empty">No asset inside.</p>
                ) : (
                  <ul className="asset-chips" aria-label={`Assets in ${zone.properties.name}`}>
                    {ids.slice(0, limit).map((id) => (
                      <li key={id}>
                        <button type="button" className="button button--chip" onClick={() => onShowAsset(id)}>
                          {id}
                          {alerting.has(`${id}|${zone.id}`) ? <span className="chip-flag"> (alert)</span> : null}
                        </button>
                      </li>
                    ))}
                  </ul>
                )}
                {ids.length > limit ? (
                  <button
                    type="button"
                    className="button button--link"
                    onClick={() => setExpanded((e) => ({ ...e, [zone.id]: limit + SHOW }))}
                  >
                    Show more ({ids.length - limit} not shown)
                  </button>
                ) : null}
              </details>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
