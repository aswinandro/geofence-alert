package com.geofencealert.util;

import java.util.List;

import com.geofencealert.exception.ApiException;

/**
 * The bbox query parameter: minLon,minLat,maxLon,maxLat in WGS84. When minLon is greater than
 * maxLon the box crosses the 180 degree meridian (RFC 7946, section 5.2) and is searched as two
 * envelopes: [minLon, 180] and [-180, maxLon].
 */
public record BoundingBox(double minLon, double minLat, double maxLon, double maxLat) {

    public static BoundingBox parse(String text) {
        if (text == null || text.isBlank()) {
            throw ApiException.validation("bbox is required: minLon,minLat,maxLon,maxLat");
        }
        String[] parts = text.split(",", -1);
        if (parts.length != 4) {
            throw ApiException.validation("bbox must have four numbers: minLon,minLat,maxLon,maxLat");
        }
        double[] v = new double[4];
        for (int i = 0; i < 4; i++) {
            try {
                v[i] = Double.parseDouble(parts[i].trim());
            } catch (NumberFormatException e) {
                throw ApiException.validation("bbox must have four numbers: minLon,minLat,maxLon,maxLat");
            }
            if (!Double.isFinite(v[i])) {
                throw ApiException.validation("bbox values must be finite numbers");
            }
        }
        BoundingBox box = new BoundingBox(v[0], v[1], v[2], v[3]);
        if (box.minLon < -180 || box.minLon > 180 || box.maxLon < -180 || box.maxLon > 180) {
            throw ApiException.validation("bbox longitudes must be from -180 to 180");
        }
        if (box.minLat < -90 || box.minLat > 90 || box.maxLat < -90 || box.maxLat > 90) {
            throw ApiException.validation("bbox latitudes must be from -90 to 90");
        }
        if (box.minLat > box.maxLat) {
            throw ApiException.validation("bbox minLat must not be greater than maxLat");
        }
        return box;
    }

    public boolean crossesAntimeridian() {
        return minLon > maxLon;
    }

    /** One or two envelopes {minLon, minLat, maxLon, maxLat} that together cover the box. */
    public List<double[]> envelopes() {
        if (crossesAntimeridian()) {
            return List.of(new double[] { minLon, minLat, 180, maxLat }, new double[] { -180, minLat, maxLon, maxLat });
        }
        return List.<double[]>of(new double[] { minLon, minLat, maxLon, maxLat });
    }
}
