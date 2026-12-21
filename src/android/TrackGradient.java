package com.outsystems.mapbox;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a loaded track into short pieces and gives each piece the colour of the gradient at
 * its place along the track, so a gradient line can be drawn with ordinary line annotations.
 *
 * Progress runs by distance over the drawn segments only: a pause gap adds no distance, so
 * the colours continue across it instead of jumping. Pieces share their end points, so the
 * line stays continuous. The iOS twin (TrackGradient.swift) uses the same rules and limits.
 */
final class TrackGradient {
    /** Most colours a gradient may have. */
    static final int MAX_COLORS = 8;
    /** About this many pieces per track: enough for a smooth gradient on a phone screen. */
    static final int TARGET_PIECES = 128;

    /** One piece: points start..end (inclusive) of segment {@code segment}, drawn in {@code color}. */
    static final class Piece {
        final int segment;
        final int start;
        final int end;
        final int color;

        Piece(int segment, int start, int end, int color) {
            this.segment = segment;
            this.start = start;
            this.end = end;
            this.color = color;
        }
    }

    private TrackGradient() {
    }

    /**
     * @param segments each segment as interleaved {lat0, lon0, lat1, lon1, ...}
     * @param colors   2..MAX_COLORS ARGB colours, spread evenly from start to end
     */
    static List<Piece> pieces(List<double[]> segments, int[] colors) {
        List<Piece> pieces = new ArrayList<>();
        if (segments == null || colors == null || colors.length == 0) return pieces;

        double total = 0;
        for (double[] segment : segments) total += length(segment);
        double step = total / TARGET_PIECES;
        double done = 0;

        for (int s = 0; s < segments.size(); s++) {
            double[] segment = segments.get(s);
            int count = segment == null ? 0 : segment.length / 2;
            if (count < 2) continue;
            int start = 0;
            double startDone = done;
            for (int i = 1; i < count; i++) {
                done += distance(segment, i - 1, i);
                if (done - startDone >= step || i == count - 1) {
                    double middle = total > 0 ? (startDone + done) / 2 / total : 0;
                    pieces.add(new Piece(s, start, i, colorAt(colors, middle)));
                    start = i;
                    startDone = done;
                }
            }
        }
        return pieces;
    }

    /** The gradient's colour at {@code t} (0 = start, 1 = end), mixed per channel. */
    static int colorAt(int[] colors, double t) {
        if (colors.length == 1) return colors[0];
        double clamped = Math.max(0, Math.min(1, t));
        double position = clamped * (colors.length - 1);
        int index = Math.min(colors.length - 2, (int) Math.floor(position));
        double mix = position - index;
        int a = colors[index];
        int b = colors[index + 1];
        return channel(a, b, 24, mix) | channel(a, b, 16, mix) | channel(a, b, 8, mix) | channel(a, b, 0, mix);
    }

    private static int channel(int a, int b, int shift, double mix) {
        int from = (a >>> shift) & 0xFF;
        int to = (b >>> shift) & 0xFF;
        return ((int) Math.round(from + (to - from) * mix) & 0xFF) << shift;
    }

    private static double length(double[] segment) {
        double total = 0;
        int count = segment == null ? 0 : segment.length / 2;
        for (int i = 1; i < count; i++) total += distance(segment, i - 1, i);
        return total;
    }

    private static double distance(double[] segment, int a, int b) {
        return LocationJitterFilter.distanceMeters(segment[a * 2], segment[a * 2 + 1], segment[b * 2], segment[b * 2 + 1]);
    }
}
