import dev.snapswitch.gesture.SnapDetector;
import java.io.BufferedReader;
import java.io.FileReader;

/** Replays capture CSVs through SnapDetector on the host. usage: java SnapHostTest file.csv ... */
public class SnapHostTest {
    public static void main(String[] args) throws Exception {
        for (String f : args) {
            SnapDetector d = new SnapDetector();
            StringBuilder hits = new StringBuilder();
            int n = 0; long t0 = -1;
            try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                r.readLine();
                for (String line; (line = r.readLine()) != null; ) {
                    String[] c = line.split(",");
                    if (c.length < 5) continue;
                    long t = Long.parseLong(c[0]);
                    if (t0 < 0) t0 = t;
                    float x = Float.parseFloat(c[2]), y = Float.parseFloat(c[3]), z = Float.parseFloat(c[4]);
                    if (c[1].equals("G")) d.onGyro(t, x, y, z);
                    else {
                        SnapDetector.Snap s = d.onAccel(t, x, y, z);
                        if (s != null) { n++; hits.append(String.format("%n    %5.1fs %s", (s.tNs - t0) / 1e9, s)); }
                    }
                }
            }
            System.out.printf("%-40s %3d%s%n", f.substring(f.lastIndexOf('/') + 1), n, hits);
        }
    }
}
