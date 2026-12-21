"""Exercise the actual Android viewport clipper independently of the SDK."""
from pathlib import Path
import subprocess
import tempfile

source = Path("src/android/MapboxPluginEntry.java").read_text()
start = source.index("    private static double side(double[]")
end = source.index("    private void installOfflineCoverage(", start)
program = """import java.util.*;
class CoverageTest {
""" + source[start:end] + """
    static double area(List<double[]> points) {
        double sum = 0;
        for (int i = 0; i < points.size(); ++i) {
            double[] a = points.get(i), b = points.get((i + 1) % points.size());
            sum += a[0]*b[1] - b[0]*a[1];
        }
        return Math.abs(sum) / 2;
    }
    static void verify(double expected, double actual) {
        if (Math.abs(expected - actual) > 1e-8 || !Double.isFinite(actual))
            throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    public static void main(String[] args) {
        double[][] rect = {{0,0},{10,0},{10,20},{0,20}};
        double[][] tilted = {{-5,1},{7,-3},{9,4},{3,6}};
        List<double[]> outer = Arrays.asList(new double[][] {
            {-30,-30},{30,-30},{30,30},{-30,30},{-30,-30}
        });
        verify(200, area(clipCoverage(outer, rect)));
        verify(area(Arrays.asList(tilted)), area(clipCoverage(outer, tilted)));
        List<double[]> partial = Arrays.asList(new double[][] {
            {-5,5},{5,5},{5,25},{-5,25},{-5,5}
        });
        verify(75, area(clipCoverage(partial, rect)));
        verify(0, area(clipCoverage(outer, new double[][]{{40,40},{50,40},{50,50},{40,50}})));
        System.out.println("Offline clipping passed");
    }
}
"""
with tempfile.TemporaryDirectory() as directory:
    path = Path(directory) / "CoverageTest.java"
    path.write_text(program)
    subprocess.run(["java", str(path)], check=True)
