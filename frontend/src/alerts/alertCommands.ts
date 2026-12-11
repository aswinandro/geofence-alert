import { api, ApiError, NETWORK_ERROR } from '../api/client';
import type { Alert, AuditEntry, User } from '../api/types';

export type AlertCommand = 'claim' | 'release' | 'resolve';

export const NOTE_MAX = 500;

export function claimAlert(alertId: string): Promise<Alert> {
  return api<Alert>(`/api/v1/alerts/${encodeURIComponent(alertId)}/claim`, { method: 'POST' });
}

export function releaseAlert(alertId: string): Promise<Alert> {
  return api<Alert>(`/api/v1/alerts/${encodeURIComponent(alertId)}/release`, { method: 'POST' });
}

export function resolveAlert(alertId: string, note: string): Promise<Alert> {
  return api<Alert>(`/api/v1/alerts/${encodeURIComponent(alertId)}/resolve`, { method: 'POST', body: { note } });
}

export function loadAudit(alertId: string, signal?: AbortSignal): Promise<{ items: AuditEntry[] }> {
  return api<{ items: AuditEntry[] }>(`/api/v1/alerts/${encodeURIComponent(alertId)}/audit`, signal ? { signal } : {});
}

/** Which commands the signed-in user may offer for an alert. The server decides; this only hides dead buttons. */
export function allowedCommands(alert: Alert, user: User): AlertCommand[] {
  if (alert.status === 'OPEN') {
    return ['claim'];
  }
  if (alert.status === 'CLAIMED' && (alert.claimedBy === user.username || user.role === 'SUPERVISOR')) {
    return ['release', 'resolve'];
  }
  return [];
}

/** Code points, as the server counts them (an emoji is one character, not two). */
export function noteLength(note: string): number {
  return Array.from(note).length;
}

const VERB: Record<AlertCommand, string> = { claim: 'claim', release: 'release', resolve: 'resolve' };

/**
 * Explains a refused command in the operator's terms. A lost race is the normal outcome of two
 * operators acting at once, so it reads as information, not as an error.
 */
export function describeFailure(error: unknown, command: AlertCommand, alert: Alert): string {
  if (!(error instanceof ApiError)) {
    return `The ${VERB[command]} did not complete: ${error instanceof Error ? error.message : 'unknown error'}.`;
  }
  const { problem } = error;
  switch (problem.code) {
    case 'ALERT_ALREADY_CLAIMED':
      return `${problem.claimedBy ?? 'Another operator'} claimed this alert first. Nothing was changed; it is theirs now.`;
    case 'NOT_ALERT_OWNER':
      return `Only ${alert.claimedBy ?? 'the owner'} or a supervisor can ${VERB[command]} this alert.`;
    case 'INVALID_STATE':
      if (command === 'resolve' && alert.status === 'OPEN') {
        return 'This alert was released and is open again. Claim it before resolving.';
      }
      return `${problem.detail ?? 'The alert has changed and no longer allows this'}. The list shows its current state.`;
    case 'VALIDATION_FAILED':
      return problem.detail ?? 'The request was not valid.';
    case 'NOT_FOUND':
      return 'This alert no longer exists.';
    case 'UNAUTHENTICATED':
      return 'Your session has ended. Please sign in again.';
    case NETWORK_ERROR:
      return `The server could not be reached, so the ${VERB[command]} may not have been applied. The list will show the real state when the connection is back.`;
    default:
      return `The ${VERB[command]} failed (${problem.code}${problem.requestId ? `, request ${problem.requestId}` : ''}).`;
  }
}
