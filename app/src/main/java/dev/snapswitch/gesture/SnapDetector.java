package dev.snapswitch.gesture;

import java.util.ArrayDeque;

/**
 * Streaming finger-snap detector over the accelerometer and gyroscope. Pure Java with no Android
 * dependencies, so the unit tests replay recorded captures through exactly this code.
 *
 * <p>A snap (with the hand wearing the watch) is one very sharp jolt: the middle finger hitting
 * the palm makes the watch ring back and forth. It's told apart from lookalikes like this:
 * <ul>
 *   <li><b>Sharp:</b> the biggest change between two accelerometer readings (the "jerk") is at
 *       least 12 m/s². Soft snaps measured 15-20; walking, typing and raising the wrist stay
 *       under 11.
 *   <li><b>Alone:</b> no other jolt for 400 ms before it or 250 ms after it, and the jolt
 *       itself is over within 250 ms. Shaking, drumming and footsteps come in runs.
 *   <li><b>A ring, not an impact:</b> a clap, knock or slap shoves the whole arm one way, so the
 *       watch's acceleration away from gravity is much bigger than the jerk (1.3-2.7× in the
 *       lookalike recording). A snap mostly rings in place (0.56-1.22×). The limit is 1.25×.
 *   <li><b>Turns about the forearm:</b> the wrist's fastest rotation during the jolt is mostly
 *       about the forearm (gyro x), at most 20 rad/s. Flicks and shakes turn faster, and many
 *       knocks and claps turn about another axis.
 * </ul>
 * It reports a snap 250 ms after the jolt, once the quiet window has passed.
 */
public final class SnapDetector {

    public static final class Params {
        public float joltThreshold = 1.5f;       // m/s² per sample: anything above is part of a jolt
        public long joltMergeNs = 60_000_000L;   // samples this close belong to one jolt (ringing)
        public float minJerk = 12f;              // m/s²
        public float maxImpactRatio = 1.25f;     // peak |accel - gravity| / peak jerk
        public long quietBeforeNs = 400_000_000L, quietAfterNs = 250_000_000L;
        public long maxDurationNs = 250_000_000L;
        public float maxGyro = 20f;              // rad/s
        public float minForearmShare = 0.8f;     // |gyro x| / |gyro| at the gyro peak
        public long gravityFromNs = 300_000_000L, gravityToNs = 50_000_000L; // window before the jolt
    }

    /** What the detector measured on a snap it reported, for logs and tuning. */
    public static final class Snap {
        /** When it was reported, and when the jolt began (what the arm pointed at just before). */
        public long tNs, startNs;
        public float jerk, impactRatio, gyro, forearmShare, durationMs;

        @Override public String toString() {
            return String.format(java.util.Locale.US, "jerk=%.1f impact=%.2f gyro=%.1f forearm=%.2f dur=%.0fms",
                    jerk, impactRatio, gyro, forearmShare, durationMs);
        }
    }

    private static final class Jolt {
        long start, end; float jerk, dev; float gx, gy, gz;
        float gravX, gravY, gravZ; boolean decided;
    }

    private static final long HISTORY_NS = 1_000_000_000L;

    private final Params p;
    private static final class Sample {
        final long t; final float x, y, z;
        Sample(long t, float x, float y, float z) { this.t = t; this.x = x; this.y = y; this.z = z; }
    }

    private final ArrayDeque<Sample> accel = new ArrayDeque<>(); // the last second, for gravity
    private Jolt current;                  // the newest jolt, still open or awaiting its verdict
    private long lastJoltEnd = Long.MIN_VALUE / 2; // end of the jolt before current
    private boolean havePrev;
    private float px, py, pz;

    public SnapDetector(Params p) { this.p = p; }

    public SnapDetector() { this(new Params()); }

    public void reset() {
        accel.clear(); current = null; havePrev = false;
        lastJoltEnd = Long.MIN_VALUE / 2;
    }

    /** Feed one gyroscope sample (rad/s). */
    public void onGyro(long t, float x, float y, float z) {
        Jolt j = current;
        if (j == null || j.decided) return;
        // The jolt's rotation: from 30 ms before it starts until 100 ms after it ends.
        if (t < j.start - 30_000_000L || t > j.end + 100_000_000L) return;
        if (x * x + y * y + z * z > j.gx * j.gx + j.gy * j.gy + j.gz * j.gz) { j.gx = x; j.gy = y; j.gz = z; }
    }

    /** Feed one accelerometer sample (m/s²). Returns a Snap when one is confirmed, else null. */
    public Snap onAccel(long t, float x, float y, float z) {
        accel.addLast(new Sample(t, x, y, z));
        while (t - accel.peekFirst().t > HISTORY_NS) accel.removeFirst();

        if (havePrev) {
            float dx = x - px, dy = y - py, dz = z - pz;
            float m = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (m > p.joltThreshold) {
                if (current != null && t - current.end < p.joltMergeNs) {
                    current.end = t;
                    current.jerk = Math.max(current.jerk, m);
                } else {
                    if (current != null) lastJoltEnd = current.end;
                    current = newJolt(t, m);
                }
            }
        }
        px = x; py = y; pz = z; havePrev = true;

        Jolt j = current;
        if (j == null || j.decided) return null;
        if (t <= j.end + 10_000_000L) {
            float ax = x - j.gravX, ay = y - j.gravY, az = z - j.gravZ;
            j.dev = Math.max(j.dev, (float) Math.sqrt(ax * ax + ay * ay + az * az));
        }
        if (t - j.end < p.quietAfterNs) return null;
        j.decided = true;
        return judge(j, t);
    }

    private Jolt newJolt(long t, float m) {
        Jolt j = new Jolt();
        j.start = j.end = t; j.jerk = m;
        // Gravity (the arm's pose) just before the jolt: the mean of 300..50 ms before it.
        double sx = 0, sy = 0, sz = 0; int n = 0;
        for (Sample v : accel) {
            if (v.t >= t - p.gravityFromNs && v.t <= t - p.gravityToNs) { sx += v.x; sy += v.y; sz += v.z; n++; }
        }
        if (n > 0) { j.gravX = (float) (sx / n); j.gravY = (float) (sy / n); j.gravZ = (float) (sz / n); }
        else { j.gravX = px; j.gravY = py; j.gravZ = pz; }
        // The deviation also counts the sample just before the jolt (10 ms lead).
        float ax = px - j.gravX, ay = py - j.gravY, az = pz - j.gravZ;
        j.dev = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        return j;
    }

    private Snap judge(Jolt j, long now) {
        if (j.jerk < p.minJerk) return null;
        if (j.start - lastJoltEnd < p.quietBeforeNs) return null;
        if (j.end - j.start > p.maxDurationNs) return null;
        float ratio = j.dev / j.jerk;
        if (ratio > p.maxImpactRatio) return null;
        float g = (float) Math.sqrt(j.gx * j.gx + j.gy * j.gy + j.gz * j.gz);
        float share = g > 0 ? Math.abs(j.gx) / g : 0;
        if (g > p.maxGyro || share < p.minForearmShare) return null;
        Snap s = new Snap();
        s.tNs = now; s.startNs = j.start; s.jerk = j.jerk; s.impactRatio = ratio; s.gyro = g; s.forearmShare = share;
        s.durationMs = (j.end - j.start) / 1e6f;
        return s;
    }
}
