package com.goodcontent.depthscaledcaveencounters;

/** One online participant, one encounter. Never put this track in the world's SavedData. */
final class DirectorDebugRun {
    static final String MOB_TAG = "DepthDirectorDebugEncounter";
    private static final int BUILDUP_SECONDS = 20;
    final DirectorSavedData.Track track;
    final boolean accelerated;
    private boolean pressureDue;
    private long pausedAt = -1;

    DirectorDebugRun(DirectorSavedData.Track original, boolean accelerated) {
        this.track = original == null ? new DirectorSavedData.Track() : original.debugCopy();
        this.accelerated = accelerated;
        pressureDue = !accelerated;
    }

    void advancePressure() { pressureDue = true; }

    // Scale only the increment allowed by the real eligibility, recovery and injury policy.
    double pressure(double previous, double next, double cadence, double depth) {
        if (next <= previous || depth <= 0) return next;
        if (pressureDue) return 1;
        double scale = Math.max(1.0, cadence / (BUILDUP_SECONDS * depth));
        return Math.min(1.0, previous + (next - previous) * scale);
    }

    int surgeTicks(DirectorPolicy.Profile profile) {
        if (!accelerated) return profile.surgeTicks();
        int remaining = (120 - BUILDUP_SECONDS) * 20 - profile.warningTicks();
        return Math.min(profile.surgeTicks(), Math.max(DirectorPolicy.PACKET_TELEGRAPH_TICKS + 1, remaining));
    }

    boolean paused() { return pausedAt >= 0; }
    long now(long tick) { return paused() ? pausedAt : tick; }
    void pause(long tick) { pausedAt = tick; }
    long resume(long tick) {
        long delay = tick - pausedAt;
        pausedAt = -1;
        return delay;
    }

    String mode() { return (accelerated ? "gauntlet" : "start") + (paused() ? ":paused" : ""); }
}
