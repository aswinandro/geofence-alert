import { useEffect, useState } from 'react';

import { api, ApiError } from '../api/client';
import type { Bounded, LiveAsset, SourceType, TrackPoint } from '../api/types';
import type { VersionedStore } from '../live/versionedStore';
import { matchingPoints } from './sourceTypes';

/** How far back the "recent track" reaches, in event time from the latest report. */
export const TRACK_WINDOW_MS = 30 * 60 * 1000;
const MAX_POINTS = 2000;

export interface TrackState {
  points: TrackPoint[];
  truncated: boolean;
  loading: boolean;
  error: string | null;
}

const EMPTY: TrackState = { points: [], truncated: false, loading: false, error: null };

/**
 * The selected asset's recent track: loaded once from the API (oldest first), then extended with
 * each newer live position, so it stays current without polling. With a source type, only points
 * of that type (CR-1: the server filters, ?sourceType=).
 */
export function useAssetTrack(
  assetId: string | null,
  assets: VersionedStore<LiveAsset>,
  reloadSeq: number,
  sourceType: SourceType | null,
): TrackState {
  const [state, setState] = useState<TrackState>(EMPTY);

  useEffect(() => {
    if (assetId === null) {
      setState(EMPTY);
      return undefined;
    }
    const controller = new AbortController();
    let points: TrackPoint[] = [];
    let loaded = false;
    setState({ ...EMPTY, loading: true });

    const latest = assets.get(assetId);
    const anchor = latest ? Date.parse(latest.observedAt) : Date.now();
    const from = new Date(anchor - TRACK_WINDOW_MS).toISOString();
    const filter = sourceType === null ? '' : `&sourceType=${sourceType}`;
    api<Bounded<TrackPoint>>(
      `/api/v1/assets/${encodeURIComponent(assetId)}/track?from=${encodeURIComponent(from)}&limit=500${filter}`,
      { signal: controller.signal },
    )
      .then((track) => {
        points = matchingPoints(track.items, sourceType);
        loaded = true;
        extend();
        setState({ points, truncated: track.truncated, loading: false, error: null });
      })
      .catch((e: unknown) => {
        if (controller.signal.aborted) return;
        setState({ ...EMPTY, error: e instanceof ApiError ? e.message : 'The track could not be loaded.' });
      });

    /** Appends the live position if it is newer than the last point; returns whether it did. */
    function extend(): boolean {
      const current = assetId === null ? undefined : assets.get(assetId);
      const last = points[points.length - 1];
      if (!current || (last && (last.reportId === current.reportId || last.observedAt >= current.observedAt))) {
        return false;
      }
      if (sourceType !== null && current.sourceType !== sourceType) {
        return false;
      }
      const point: TrackPoint = {
        reportId: current.reportId,
        observedAt: current.observedAt,
        lat: current.lat,
        lon: current.lon,
        source: current.source ?? null,
        ...(current.sourceType ? { sourceType: current.sourceType } : {}),
      };
      points = [...points, point].slice(-MAX_POINTS);
      return true;
    }

    const unsubscribe = assets.subscribe(() => {
      if (loaded && extend()) {
        setState((s) => ({ ...s, points }));
      }
    });
    return () => {
      controller.abort();
      unsubscribe();
    };
  }, [assetId, assets, reloadSeq, sourceType]);

  return state;
}
