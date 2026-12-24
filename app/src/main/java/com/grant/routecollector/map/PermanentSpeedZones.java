package com.grant.routecollector.map;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Replay permanent observations on a linear, connected road, independent of travel direction. */
public final class PermanentSpeedZones {
    private PermanentSpeedZones() {}
    public static final class Observation {
        public final long id, timestamp;
        public final double metres;
        public final int speed, direction;
        // direction is +1/-1 along the road geometry, or 0 if unknown.
        public Observation(long id, long timestamp, double metres, int speed, int direction) {
            this.id = id; this.timestamp = timestamp; this.metres = metres;
            this.speed = speed; this.direction = direction;
        }
    }

    /** Returns the observation that establishes the queried position, or null if ambiguous.
     * The first observation is a road-wide default. Later observations change the
     * interval ahead, bounded by prior observations. With no prior marker behind,
     * extend the interval back to the road end. An unknown direction cannot split
     * A boundary belongs to the interval beginning at that observation.
     */
    public static Observation at(List<Observation> observations, double metres) {
        if (!Double.isFinite(metres)) return null;
        List<Observation> sorted = new ArrayList<>(observations);
        sorted.sort(Comparator.comparingLong((Observation o) -> o.timestamp).thenComparingLong(o -> o.id));
        List<Observation> anchors = new ArrayList<>();
        Observation answer = null;
        for (Observation next : sorted) {
            if (!Double.isFinite(next.metres) || next.speed < 20 || next.speed > 120) continue;
            if (anchors.isEmpty()) {
                anchors.add(next);
                answer = next;
                continue;
            }
            if (next.direction != 1 && next.direction != -1) continue;
            double behind = Double.NEGATIVE_INFINITY, ahead = Double.POSITIVE_INFINITY;
            double local = next.metres * next.direction;
            for (Observation old : anchors) {
                double p = old.metres * next.direction;
                if (p < local) behind = Math.max(behind, p);
                if (p > local) ahead = Math.min(ahead, p);
            }
            double start = Double.isFinite(behind) ? local : Double.NEGATIVE_INFINITY;
            double query = metres * next.direction;
            if (query >= start && query < ahead) answer = next;
            // All observations stay on disk; this merely registers a split anchor.
            anchors.add(next);
        }
        return answer;
    }
}
