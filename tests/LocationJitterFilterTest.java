package com.outsystems.mapbox;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/**
 * Runs src/android/LocationJitterFilter.java against tests/fixtures/location-scenarios.txt.
 * The iOS twin (tests/location-filter-main.swift) runs the same file, so both platforms
 * must make the same decision for every fix.
 *
 *   javac -d out src/android/LocationJitterFilter.java tests/LocationJitterFilterTest.java
 *   java -cp out com.outsystems.mapbox.LocationJitterFilterTest [fixture] [--print]
 *
 * --print writes the fixture back with every "?" replaced by the actual result.
 */
public class LocationJitterFilterTest {
    private static final double ORIGIN_LAT = 17.68;
    private static final double ORIGIN_LON = 83.25;
    private static final double METERS_PER_DEGREE = 111_320.0;
    private static final long CLOCK_BASE_MS = 1_000_000_000L;

    private static int failures = 0;

    private static long ms(String seconds) {
        return CLOCK_BASE_MS + Math.round(Double.parseDouble(seconds) * 1000.0);
    }

    private static double num(String token) {
        return "-".equals(token) || "nan".equals(token) ? Double.NaN : Double.parseDouble(token);
    }

    private static void fail(String scenario, int line, String message) {
        failures++;
        System.err.println("FAIL " + scenario + " (line " + line + "): " + message);
    }

    public static void main(String[] args) throws Exception {
        String path = "tests/fixtures/location-scenarios.txt";
        boolean print = false;
        for (String arg : args) {
            if ("--print".equals(arg)) print = true; else path = arg;
        }
        List<String> lines = Files.readAllLines(Paths.get(path), StandardCharsets.UTF_8);
        StringBuilder printed = new StringBuilder();

        LocationJitterFilter filter = null;
        String scenario = "";
        int records = 0;
        int segments = 0;
        int scenarios = 0;
        int fixes = 0;

        for (int index = 0; index < lines.size(); index++) {
            String raw = lines.get(index);
            String line = raw.trim();
            int lineNumber = index + 1;
            String out = raw;
            if (line.isEmpty() || line.startsWith("#")) {
                printed.append(out).append('\n');
                continue;
            }
            String[] parts = line.split("\\s+");
            switch (parts[0]) {
                case "scenario": {
                    scenario = parts[1];
                    filter = new LocationJitterFilter();
                    filter.setProfile(LocationJitterFilter.profileNamed(parts[2]));
                    if (!LocationJitterFilter.isKnownProfile(parts[2])) {
                        fail(scenario, lineNumber, "unknown profile " + parts[2]);
                    }
                    records = 0;
                    segments = 0;
                    scenarios++;
                    break;
                }
                case "fix": {
                    int arrow = line.indexOf("=>");
                    String[] input = line.substring(0, arrow).trim().split("\\s+");
                    String[] expect = line.substring(arrow + 2).trim().split("\\s+");
                    long time = ms(input[1]);
                    long now = time;
                    for (int i = 7; i < input.length; i++) {
                        if (input[i].startsWith("now=")) now = ms(input[i].substring(4));
                    }
                    double north = Double.parseDouble(input[2]);
                    double east = Double.parseDouble(input[3]);
                    double lat = ORIGIN_LAT + north / METERS_PER_DEGREE;
                    double lon = ORIGIN_LON + east / (METERS_PER_DEGREE * Math.cos(Math.toRadians(ORIGIN_LAT)));
                    LocationJitterFilter.Fix fix = new LocationJitterFilter.Fix(
                        lat, lon, num(input[4]), num(input[5]), num(input[6]), time);
                    LocationJitterFilter.Result result = filter.process(fix, now);
                    fixes++;
                    if (result.record) records++;
                    if (result.startSegment) segments++;

                    StringBuilder actual = new StringBuilder(result.decision.code);
                    if (result.record) actual.append(" record");
                    if (result.startSegment) actual.append(" segment");
                    if ("?".equals(expect[0])) {
                        out = line.substring(0, arrow + 2) + " " + actual;
                        break;
                    }
                    if (!expect[0].equals(result.decision.code)) {
                        fail(scenario, lineNumber, "expected " + expect[0] + " but got " + result.decision.code);
                    }
                    boolean wantRecord = false;
                    boolean wantSegment = false;
                    for (int i = 1; i < expect.length; i++) {
                        String token = expect[i];
                        if ("record".equals(token)) wantRecord = true;
                        else if ("segment".equals(token)) wantSegment = true;
                        else if ("display".equals(token) && !result.moveDisplay) fail(scenario, lineNumber, "expected the dot to move");
                        else if ("nodisplay".equals(token) && result.moveDisplay) fail(scenario, lineNumber, "expected the dot to stay");
                        else if (token.startsWith("speed=")) {
                            double want = Double.parseDouble(token.substring(6));
                            if (Math.abs(want - result.speedMps) > 0.05) {
                                fail(scenario, lineNumber, "expected speed " + want + " but got " + result.speedMps);
                            }
                        }
                    }
                    if (wantRecord != result.record) fail(scenario, lineNumber, "record flag is " + result.record);
                    if (wantSegment != result.startSegment) fail(scenario, lineNumber, "segment flag is " + result.startSegment);
                    break;
                }
                case "status": {
                    String actual = filter.gpsStatus(ms(parts[1]));
                    if ("?".equals(parts[2])) out = "status " + parts[1] + " " + actual;
                    else if (!parts[2].equals(actual)) fail(scenario, lineNumber, "expected status " + parts[2] + " but got " + actual);
                    break;
                }
                case "finish": {
                    String actual = filter.finishPoint() == null ? "none" : "record";
                    if ("?".equals(parts[1])) out = "finish " + actual;
                    else if (!parts[1].equals(actual)) fail(scenario, lineNumber, "expected finish " + parts[1] + " but got " + actual);
                    break;
                }
                case "records": {
                    if ("?".equals(parts[1])) out = "records " + records;
                    else if (Integer.parseInt(parts[1]) != records) fail(scenario, lineNumber, "expected " + parts[1] + " records but got " + records);
                    break;
                }
                case "segments": {
                    if ("?".equals(parts[1])) out = "segments " + segments;
                    else if (Integer.parseInt(parts[1]) != segments) fail(scenario, lineNumber, "expected " + parts[1] + " segments but got " + segments);
                    break;
                }
                case "end":
                    filter = null;
                    break;
                default:
                    fail(scenario, lineNumber, "unknown directive " + parts[0]);
            }
            printed.append(out).append('\n');
        }

        if (print) {
            System.out.print(printed);
            return;
        }
        if (scenarios == 0 || fixes == 0) {
            fail("", 0, "no scenarios were run");
        }
        if (failures > 0) {
            throw new AssertionError(failures + " location filter check(s) failed");
        }
        System.out.println("Android location filter: " + scenarios + " scenarios, " + fixes + " fixes passed");
    }
}
