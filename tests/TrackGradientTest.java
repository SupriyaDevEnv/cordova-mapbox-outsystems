package com.outsystems.mapbox;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.outsystems.mapbox.TrackGradient.Piece;

/**
 * Checks how a loaded track is split into gradient pieces. Plain Java, no Mapbox classes:
 *   javac -d out src/android/LocationJitterFilter.java src/android/TrackGradient.java tests/TrackGradientTest.java
 *   java -cp out com.outsystems.mapbox.TrackGradientTest
 */
public final class TrackGradientTest {
    private static int failures = 0;
    private static int checks = 0;

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) {
            failures++;
            System.err.println("FAIL " + message);
        }
    }

    /** A straight line north from (0,0) with {@code count} points {@code spacing} metres apart. */
    private static double[] line(double startNorth, int count, double spacing) {
        double[] points = new double[count * 2];
        for (int i = 0; i < count; i++) {
            points[i * 2] = (startNorth + i * spacing) / 111_195.0;
            points[i * 2 + 1] = 0;
        }
        return points;
    }

    private static final int GREEN = 0xFF2E7D32;
    private static final int GREY = 0xFF9E9E9E;
    private static final int BLUE = 0xFF1E88E5;

    public static void main(String[] args) {
        int[] three = {GREEN, GREY, BLUE};

        // Colour mixing.
        check(TrackGradient.colorAt(three, 0) == GREEN, "start colour");
        check(TrackGradient.colorAt(three, 1) == BLUE, "end colour");
        check(TrackGradient.colorAt(three, 0.5) == GREY, "middle stop");
        check(TrackGradient.colorAt(three, -3) == GREEN && TrackGradient.colorAt(three, 7) == BLUE, "clamped");
        check(TrackGradient.colorAt(new int[]{0xFF000000, 0xFFFFFFFF}, 0.5) == 0xFF808080, "half mix");
        check(TrackGradient.colorAt(new int[]{0x00FF0000, 0xFFFF0000}, 0.5) == 0x80FF0000, "alpha mixes too");

        // A short live track: every step is its own piece, colours run green to blue.
        List<Piece> few = pieces(Arrays.asList(line(0, 19, 5)), three);
        check(few.size() == 18, "19 points give 18 pieces, got " + few.size());
        check(continuous(few), "short track pieces share end points");
        check(redOf(few.get(0).color) < redOf(few.get(9).color), "colour moves toward grey");
        check(few.get(17).color != BLUE || few.size() == 1, "last piece is coloured at its middle");

        // A long track is capped near TARGET_PIECES, whatever the point count.
        List<Piece> many = pieces(Arrays.asList(line(0, 20_000, 1)), three);
        check(many.size() >= TrackGradient.TARGET_PIECES - 1 && many.size() <= TrackGradient.TARGET_PIECES + 1,
            "20 000 points give about " + TrackGradient.TARGET_PIECES + " pieces, got " + many.size());
        check(continuous(many), "long track pieces share end points");
        check(many.get(many.size() - 1).end == 19_999, "last piece reaches the last point");

        // A pause gap: two segments; progress continues across the gap, no piece spans it.
        double[] before = line(0, 11, 10);      // 100 m
        double[] after = line(500, 11, 10);     // 100 m, 400 m away
        List<Piece> paused = pieces(Arrays.asList(before, after), three);
        boolean bothSegments = false;
        for (Piece p : paused) {
            check(p.segment == 0 || p.segment == 1, "piece in a real segment");
            if (p.segment == 1) bothSegments = true;
        }
        check(bothSegments, "second segment drawn");
        Piece lastBefore = null;
        Piece firstAfter = null;
        for (Piece p : paused) {
            if (p.segment == 0) lastBefore = p;
            if (p.segment == 1 && firstAfter == null) firstAfter = p;
        }
        check(lastBefore != null && firstAfter != null
                && Math.abs(redOf(lastBefore.color) - redOf(firstAfter.color)) <= 12,
            "colours carry on across the pause gap instead of jumping");
        check(firstAfter != null && firstAfter.start == 0, "second segment starts at its own first point");

        // A one-point segment (a pause right after resume) is skipped, the rest still drawn.
        List<Piece> withDot = pieces(Arrays.asList(line(0, 5, 5), line(100, 1, 5), line(200, 5, 5)), three);
        boolean skipped = true;
        for (Piece p : withDot) if (p.segment == 1) skipped = false;
        check(skipped && !withDot.isEmpty(), "one-point segment skipped");

        // All points on one spot: still drawn, in the start colour, without dividing by zero.
        List<Piece> still = pieces(Arrays.asList(new double[]{1, 1, 1, 1, 1, 1}), three);
        check(still.size() >= 1 && still.get(0).color == GREEN, "zero-length track uses the start colour");

        // Nothing to draw.
        check(pieces(new ArrayList<>(), three).isEmpty(), "no segments");
        check(TrackGradient.pieces(Arrays.asList(line(0, 5, 5)), new int[0]).isEmpty(), "no colours");

        if (failures > 0) {
            System.err.println("Track gradient: " + failures + " of " + checks + " checks failed");
            System.exit(1);
        }
        System.out.println("Track gradient: " + checks + " checks passed");
    }

    private static List<Piece> pieces(List<double[]> segments, int[] colors) {
        return TrackGradient.pieces(segments, colors);
    }

    private static boolean continuous(List<Piece> pieces) {
        for (int i = 1; i < pieces.size(); i++) {
            Piece a = pieces.get(i - 1);
            Piece b = pieces.get(i);
            if (a.segment == b.segment && a.end != b.start) return false;
        }
        return true;
    }

    private static int redOf(int color) {
        return (color >>> 16) & 0xFF;
    }
}
