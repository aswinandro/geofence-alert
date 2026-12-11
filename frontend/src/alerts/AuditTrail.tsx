import { useEffect, useState } from 'react';

import type { AuditEntry } from '../api/types';
import { formatUtc } from '../util/format';
import { loadAudit } from './alertCommands';

/** The alert's audit trail, loaded when opened. */
export function AuditTrail({ alertId, version }: { alertId: string; version: number }) {
  const [entries, setEntries] = useState<AuditEntry[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    loadAudit(alertId, controller.signal)
      .then((r) => {
        setEntries(r.items);
        setError(null);
      })
      .catch(() => {
        if (!controller.signal.aborted) setError('The history could not be loaded.');
      });
    return () => controller.abort();
  }, [alertId, version]);

  if (error) {
    return <p className="audit audit--error">{error}</p>;
  }
  if (entries === null) {
    return <p className="audit">Loading history…</p>;
  }
  return (
    <ol className="audit" aria-label={`History of alert ${alertId}`}>
      {entries.map((e, i) => (
        <li key={i}>
          <time dateTime={e.at}>{formatUtc(e.at)}</time> — {e.actor} {e.action.toLowerCase()}
          {e.fromStatus ? ` (${e.fromStatus.toLowerCase()} → ${e.toStatus.toLowerCase()})` : ''}
        </li>
      ))}
    </ol>
  );
}
