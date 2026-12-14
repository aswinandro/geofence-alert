import 'maplibre-gl/dist/maplibre-gl.css';

import maplibregl, {
  type GeoJSONSource,
  type LngLatBoundsLike,
  type MapLayerMouseEvent,
  type StyleSpecification,
} from 'maplibre-gl';
import { useEffect, useRef } from 'react';

import type { Feature, FeatureCollection } from 'geojson';

import type { LiveAlert, LiveAsset, ZoneFeature } from '../api/types';
import type { VersionedStore } from '../live/versionedStore';
import { boundsOf, labelPoint, unwrapLongitudes, zoneOutlines, zonePositions, type Position } from './geo';
import { assetIcons, iconName, PIXEL_RATIO } from './icons';

/** Least time between two redraws of the asset layer. */
const REDRAW_MS = 250;

/**
 * No basemap, no glyphs, no sprite, no remote source: nothing to fetch, so the map works on a
 * network without internet. Labels for zones are HTML markers (there are only a few), so no font
 * file is needed either. A 10° graticule gives orientation.
 */
function offlineStyle(): StyleSpecification {
  const lines: Feature[] = [];
  for (let lon = -180; lon <= 180; lon += 10) {
    lines.push({ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: [[lon, -85], [lon, 85]] } });
  }
  for (let lat = -80; lat <= 80; lat += 10) {
    lines.push({ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: [[-180, lat], [180, lat]] } });
  }
  return {
    version: 8,
    sources: { graticule: { type: 'geojson', data: { type: 'FeatureCollection', features: lines } } },
    layers: [
      { id: 'background', type: 'background', paint: { 'background-color': '#0b1220' } },
      { id: 'graticule', type: 'line', source: 'graticule', paint: { 'line-color': '#1e2a3d', 'line-width': 1 } },
    ],
  };
}

export interface MapViewProps {
  assets: VersionedStore<LiveAsset>;
  alerts: VersionedStore<LiveAlert>;
  zones: ZoneFeature[];
  selectedAssetId: string | null;
  /** Changes each time the map should centre on the selected asset. */
  focusSeq: number;
  track: Position[] | null;
  onSelectAsset: (assetId: string) => void;
}

function emptyCollection(): FeatureCollection {
  return { type: 'FeatureCollection', features: [] };
}

export function MapView({ assets, alerts, zones, selectedAssetId, focusSeq, track, onSelectAsset }: MapViewProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const mapRef = useRef<maplibregl.Map | null>(null);
  const readyRef = useRef(false);
  const onSelectRef = useRef(onSelectAsset);
  onSelectRef.current = onSelectAsset;

  // Create the map once.
  useEffect(() => {
    const container = containerRef.current;
    if (!container) {
      return undefined;
    }
    const map = new maplibregl.Map({
      container,
      style: offlineStyle(),
      center: [175, 38],
      zoom: 4,
      attributionControl: false,
      dragRotate: false,
      pitchWithRotate: false,
      maxPitch: 0,
      renderWorldCopies: true,
    });
    map.touchZoomRotate.disableRotation();
    map.keyboard.disableRotation();
    map.addControl(new maplibregl.NavigationControl({ showCompass: false }), 'top-right');
    map.addControl(new maplibregl.ScaleControl({ unit: 'nautical' }), 'bottom-right');
    mapRef.current = map;

    map.on('load', () => {
      for (const [name, image] of Object.entries(assetIcons())) {
        map.addImage(name, image, { pixelRatio: PIXEL_RATIO });
      }
      map.addSource('zones', { type: 'geojson', data: emptyCollection() });
      map.addSource('zone-outlines', { type: 'geojson', data: emptyCollection() });
      map.addSource('track', { type: 'geojson', data: emptyCollection() });
      map.addSource('assets', { type: 'geojson', data: emptyCollection() });

      map.addLayer({
        id: 'zone-fill',
        type: 'fill',
        source: 'zones',
        paint: {
          'fill-color': ['match', ['get', 'class'], 'RESTRICTED', '#ef4444', '#f59e0b'],
          'fill-opacity': ['match', ['get', 'class'], 'RESTRICTED', 0.22, 0.12],
        },
      });
      map.addLayer({
        id: 'zone-line-restricted',
        type: 'line',
        source: 'zone-outlines',
        filter: ['==', ['get', 'class'], 'RESTRICTED'],
        paint: { 'line-color': '#f87171', 'line-width': 2 },
      });
      map.addLayer({
        id: 'zone-line-advisory',
        type: 'line',
        source: 'zone-outlines',
        filter: ['==', ['get', 'class'], 'ADVISORY'],
        paint: { 'line-color': '#fbbf24', 'line-width': 1.5, 'line-dasharray': [3, 2] },
      });
      map.addLayer({
        id: 'track-line',
        type: 'line',
        source: 'track',
        paint: { 'line-color': '#e2e8f0', 'line-width': 2, 'line-opacity': 0.8 },
      });
      map.addLayer({
        id: 'track-points',
        type: 'circle',
        source: 'track',
        filter: ['==', ['geometry-type'], 'Point'],
        paint: { 'circle-radius': 2.5, 'circle-color': '#e2e8f0' },
      });
      map.addLayer({
        id: 'assets',
        type: 'symbol',
        source: 'assets',
        layout: {
          'icon-image': ['get', 'icon'],
          'icon-rotate': ['get', 'h'],
          'icon-rotation-alignment': 'map',
          'icon-allow-overlap': true,
          'icon-ignore-placement': true,
          'symbol-sort-key': ['get', 'z'],
        },
      });
      map.addLayer({
        id: 'asset-selected',
        type: 'circle',
        source: 'assets',
        filter: ['==', ['get', 'id'], ''],
        paint: {
          'circle-radius': 14,
          'circle-color': 'rgba(0,0,0,0)',
          'circle-stroke-color': '#ffffff',
          'circle-stroke-width': 3,
        },
      });

      map.on('click', 'assets', (e: MapLayerMouseEvent) => {
        const id = e.features?.[0]?.properties?.['id'];
        if (typeof id === 'string') {
          onSelectRef.current(id);
        }
      });
      map.on('mouseenter', 'assets', () => {
        map.getCanvas().style.cursor = 'pointer';
      });
      map.on('mouseleave', 'assets', () => {
        map.getCanvas().style.cursor = '';
      });
      readyRef.current = true;
      map.fire('geofence:ready');
    });

    return () => {
      readyRef.current = false;
      mapRef.current = null;
      map.remove();
    };
  }, []);

  // Zones and their labels.
  useEffect(() => {
    const map = mapRef.current;
    if (!map || zones.length === 0) {
      return undefined;
    }
    const markers: maplibregl.Marker[] = [];
    const apply = (): void => {
      (map.getSource('zones') as GeoJSONSource | undefined)?.setData({
        type: 'FeatureCollection',
        features: zones.map((z) => ({ ...z, properties: { ...z.properties } })),
      });
      // Outlines without the 180° cut, so a zone crossing the meridian reads as one zone.
      (map.getSource('zone-outlines') as GeoJSONSource | undefined)?.setData({
        type: 'FeatureCollection',
        features: zones.map((z) => ({
          type: 'Feature' as const,
          properties: { ...z.properties },
          geometry: { type: 'MultiLineString' as const, coordinates: zoneOutlines(z) },
        })),
      });
      for (const zone of zones) {
        const at = labelPoint(zone);
        if (!at) continue;
        const el = document.createElement('div');
        el.className = `zone-label zone-label--${zone.properties.class.toLowerCase()}`;
        el.setAttribute('aria-hidden', 'true'); // the zone list is the accessible equivalent
        const name = document.createElement('span');
        name.textContent = zone.properties.name;
        const cls = document.createElement('small');
        cls.textContent = zone.properties.class;
        el.append(name, cls);
        markers.push(new maplibregl.Marker({ element: el }).setLngLat(at).addTo(map));
      }
      const bounds = boundsOf(zones.flatMap(zonePositions));
      if (bounds) {
        map.fitBounds([[bounds[0], bounds[1]], [bounds[2], bounds[3]]] as LngLatBoundsLike, { padding: 40, duration: 0 });
      }
    };
    if (readyRef.current) {
      apply();
    } else {
      map.once('geofence:ready', apply);
    }
    return () => {
      map.off('geofence:ready', apply);
      markers.forEach((m) => m.remove());
    };
  }, [zones]);

  // Asset positions: redrawn from the stores at most every REDRAW_MS.
  useEffect(() => {
    const map = mapRef.current;
    if (!map) {
      return undefined;
    }
    let timer: ReturnType<typeof setTimeout> | null = null;
    let last = 0;
    const redraw = (): void => {
      timer = null;
      if (!readyRef.current) {
        schedule();
        return;
      }
      last = performance.now();
      const alerting = new Set<string>();
      for (const alert of alerts.values()) {
        if (alert.status !== 'RESOLVED') alerting.add(alert.assetId);
      }
      const features: Feature[] = [];
      for (const a of assets.values()) {
        const hasHeading = a.headingDeg !== null && a.headingDeg !== undefined;
        const alert = alerting.has(a.assetId);
        features.push({
          type: 'Feature',
          geometry: { type: 'Point', coordinates: [a.lon, a.lat] },
          properties: { id: a.assetId, h: hasHeading ? a.headingDeg : 0, icon: iconName(hasHeading, alert), z: alert ? 1 : 0 },
        });
      }
      (map.getSource('assets') as GeoJSONSource | undefined)?.setData({ type: 'FeatureCollection', features });
    };
    const schedule = (): void => {
      if (timer === null) {
        timer = setTimeout(redraw, Math.max(0, last + REDRAW_MS - performance.now()));
      }
    };
    const offAssets = assets.subscribe(schedule);
    const offAlerts = alerts.subscribe(schedule);
    schedule();
    return () => {
      offAssets();
      offAlerts();
      if (timer !== null) clearTimeout(timer);
    };
  }, [assets, alerts]);

  // Selection ring.
  useEffect(() => {
    const map = mapRef.current;
    if (!map) return undefined;
    const apply = (): void => {
      map.setFilter('asset-selected', ['==', ['get', 'id'], selectedAssetId ?? '']);
    };
    if (readyRef.current) apply();
    else map.once('geofence:ready', apply);
    return () => {
      map.off('geofence:ready', apply);
    };
  }, [selectedAssetId]);

  // Centre on the selected asset when asked to.
  useEffect(() => {
    const map = mapRef.current;
    if (!map || focusSeq === 0 || !selectedAssetId) return;
    const asset = assets.get(selectedAssetId);
    if (asset) {
      map.easeTo({ center: [asset.lon, asset.lat], zoom: Math.max(map.getZoom(), 7), duration: 500 });
    }
    // selectedAssetId is read at the time of the request only
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [focusSeq]);

  // Track of the selected asset.
  useEffect(() => {
    const map = mapRef.current;
    if (!map) return undefined;
    const apply = (): void => {
      const source = map.getSource('track') as GeoJSONSource | undefined;
      if (!source) return;
      if (!track || track.length === 0) {
        source.setData(emptyCollection());
        return;
      }
      const line = unwrapLongitudes(track);
      source.setData({
        type: 'FeatureCollection',
        features: [
          { type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: line } },
          ...line.map((p): Feature => ({ type: 'Feature', properties: {}, geometry: { type: 'Point', coordinates: p } })),
        ],
      });
    };
    if (readyRef.current) apply();
    else map.once('geofence:ready', apply);
    return () => {
      map.off('geofence:ready', apply);
    };
  }, [track]);

  return <div ref={containerRef} className="map" role="region" aria-label="Map of assets and zones. The zone list gives the same information without the map." />;
}

