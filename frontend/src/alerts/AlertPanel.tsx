import { useCallback, useMemo, useRef, useState } from 'react';

import type { Alert, LiveAlert, User, ZoneFeature } from '../api/types';
import { useStoreRevision } from '../live/hooks';
import type { VersionedStore } from '../live/versionedStore';
import type { AlertCommand } from './alertCommands';
import { AlertItem } from './AlertItem';

type Filter = 'active' | 'mine' | 'resolved';
const PAGE = 100;

export interface AlertPanelProps {
  alerts: VersionedStore<LiveAlert>;
  user: User;
  zonesById: Map<string, ZoneFeature>;
  onShowAsset: (assetId: string) => void;
}

interface Override {
  alert: Alert;
  baseVersion: number;
}

const PAST: Record<AlertCommand, string> = { claim: 'claimed', release: 'released', resolve: 'resolved' };

/**
 * Live list of alerts with the operator workflow. Re-renders at most every 300 ms whatever the
 * alert rate, and draws at most `shown` rows, so it stays usable during a burst.
 */
export function AlertPanel({ alerts, user, zonesById, onShowAsset }: AlertPanelProps) {
  const revision = useStoreRevision(alerts, 300);
  const [filter, setFilter] = useState<Filter>('active');
  const [shown, setShown] = useState(PAGE);
  const [status, setStatus] = useState('');
  const overrides = useRef(new Map<string, Override>());
  const [overrideTick, setOverrideTick] = useState(0);
  const headingRef = useRef<HTMLHeadingElement>(null);

  // A command's answer is shown at once; the live update (a higher version) then takes over.
  const onCommandDone = useCallback((command: AlertCommand, result: Alert, baseVersion: number) => {
    overrides.current.set(result.alertId, { alert: result, baseVersion });
    setOverrideTick((t) => t + 1);
    setStatus(`Alert ${result.alertId} ${PAST[command]}.`);
    if (command === 'resolve') {
      // The row leaves the active list; keep the keyboard user in the panel.
      headingRef.current?.focus();
    }
  }, []);

  const lists = useMemo(() => {
    const active: LiveAlert[] = [];
    const mine: LiveAlert[] = [];
    const resolved: LiveAlert[] = [];
    for (const stored of alerts.values()) {
      const override = overrides.current.get(stored.alertId);
      let alert = stored;
      if (override) {
        if (stored.version > override.baseVersion) {
          overrides.current.delete(stored.alertId);
        } else {
          alert = { ...stored, ...override.alert, version: stored.version };
        }
      }
      if (alert.status === 'RESOLVED') {
        resolved.push(alert);
      } else {
        active.push(alert);
        if (alert.claimedBy === user.username && alert.status === 'CLAIMED') mine.push(alert);
      }
    }
    // Open before claimed, then longest waiting first; resolved: most recent first.
    const waiting = (a: LiveAlert, b: LiveAlert): number =>
      (a.status === b.status ? 0 : a.status === 'OPEN' ? -1 : 1) || a.openedAt.localeCompare(b.openedAt);
    active.sort(waiting);
    mine.sort(waiting);
    resolved.sort((a, b) => (b.resolvedAt ?? '').localeCompare(a.resolvedAt ?? ''));
    return { active, mine, resolved };
    // revision and overrideTick are the change signals for the store and the overrides
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [alerts, revision, overrideTick, user.username]);

  const list = lists[filter];
  const open = lists.active.filter((a) => a.status === 'OPEN').length;
  const labels: Record<Filter, string> = {
    active: `Active (${lists.active.length})`,
    mine: `Mine (${lists.mine.length})`,
    resolved: `Resolved this session (${lists.resolved.length})`,
  };

  return (
    <section className="alert-panel" aria-labelledby="alert-panel-title">
      <h2 id="alert-panel-title" ref={headingRef} tabIndex={-1}>
        Alerts <span className="count">{open} open</span>
      </h2>
      <div className="filters" role="group" aria-label="Show alerts">
        {(Object.keys(labels) as Filter[]).map((f) => (
          <button
            key={f}
            type="button"
            className="button filter"
            aria-pressed={filter === f}
            onClick={() => {
              setFilter(f);
              setShown(PAGE);
            }}
          >
            {labels[f]}
          </button>
        ))}
      </div>
      <p className="sr-only" role="status">
        {status}
      </p>
      {list.length === 0 ? (
        <p className="empty">{filter === 'resolved' ? 'No alert resolved since the console was opened.' : 'No alerts.'}</p>
      ) : (
        <ul className="alert-list" aria-label={labels[filter]}>
          {list.slice(0, shown).map((alert) => (
            <li key={alert.alertId}>
              <AlertItem
                alert={alert}
                user={user}
                zoneName={zonesById.get(alert.zoneId)?.properties.name ?? alert.zoneId}
                onCommandDone={onCommandDone}
                onShowAsset={onShowAsset}
              />
            </li>
          ))}
        </ul>
      )}
      {list.length > shown ? (
        <button type="button" className="button" onClick={() => setShown((n) => n + PAGE)}>
          Show {Math.min(PAGE, list.length - shown)} more of {list.length - shown}
        </button>
      ) : null}
    </section>
  );
}
