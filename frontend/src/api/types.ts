/**
 * Types of the API, following docs/api/openapi.yaml (the fixed contract) and the console-only
 * live endpoints. Timestamps are ISO-8601 strings in UTC with milliseconds.
 */

export type Role = 'INGEST' | 'OPERATOR' | 'SUPERVISOR';

export interface User {
  username: string;
  role: Role;
}

export interface LoginResponse {
  accessToken: string;
  tokenType: string;
  expiresInSec: number;
  user: User;
}

export interface AssetPosition {
  assetId: string;
  kind?: string | null;
  reportId: string;
  observedAt: string;
  lat: number;
  lon: number;
  speedKn?: number | null;
  headingDeg?: number | null;
  source?: string | null;
}

/** CR-1 (API 1.1.0): the kind of sensor, derived from source by the server. */
export type SourceType = 'SATELLITE' | 'GROUND' | 'MOBILE' | 'UNKNOWN';

export interface TrackPoint {
  reportId: string;
  observedAt: string;
  lat: number;
  lon: number;
  source?: string | null;
  /** Always present from a 1.1.0 server; absent from a 1.0.0 one during a rolling upgrade. */
  sourceType?: SourceType;
}

export type AlertStatus = 'OPEN' | 'CLAIMED' | 'RESOLVED';

export interface Alert {
  alertId: string;
  assetId: string;
  zoneId: string;
  status: AlertStatus;
  openedAt: string;
  triggerReportId: string;
  triggerObservedAt?: string;
  claimedBy?: string | null;
  claimedAt?: string | null;
  resolvedBy?: string | null;
  resolvedAt?: string | null;
  resolutionNote?: string | null;
}

export type AuditAction = 'OPENED' | 'CLAIMED' | 'RELEASED' | 'RESOLVED';

export interface AuditEntry {
  at: string;
  actor: string;
  action: AuditAction;
  fromStatus?: AlertStatus | null;
  toStatus: AlertStatus;
}

export interface Bounded<T> {
  items: T[];
  truncated: boolean;
}

export interface Page<T> {
  items: T[];
  nextCursor: string | null;
}

/** RFC 9457 problem with the contract's catalogue code; `claimedBy` comes with ALERT_ALREADY_CLAIMED. */
export interface Problem {
  type?: string;
  title: string;
  status: number;
  code: string;
  detail?: string;
  instance?: string;
  requestId?: string;
  claimedBy?: string;
}

// ---- Console-only endpoints (additions to the contract) ----

/** A position on the live stream or in the live snapshot: AssetPosition plus covering zones and change version. */
export interface LiveAsset extends AssetPosition {
  zoneIds: string[];
  version: number;
  /** Since 1.1.0; absent from a 1.0.0 server. */
  sourceType?: SourceType;
}

/** An alert on the live stream or in the live snapshot: Alert plus change version. */
export interface LiveAlert extends Alert {
  version: number;
}

/** First event of every stream. */
export interface Hello {
  instance: string;
  serverTime: string;
  heartbeatSec: number;
}

export type ZoneClass = 'RESTRICTED' | 'ADVISORY';

export interface ZoneFeature {
  type: 'Feature';
  id: string;
  properties: { zoneId: string; name: string; class: ZoneClass };
  geometry: { type: 'MultiPolygon'; coordinates: number[][][][] };
}

export interface ZoneCollection {
  type: 'FeatureCollection';
  features: ZoneFeature[];
}
