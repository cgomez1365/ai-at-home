package com.brokengear.aiathome;

/**
 * Decides when a spoken command is over: 2.5 s with no new words after speech began (5 s when the sentence
 * plainly is not finished: "... and", "... to the"), at most 30 s in total, or 8 s of nothing at all. Pure Java: unit-tested on a plain JVM.
 * Activity = the partial transcript changed, or a frame is clearly louder than the room noise.
 */
public final class VoiceEndpointer {
    public enum Verdict { CONTINUE, DONE, NOTHING_HEARD, MAX_LENGTH }

    public static final long SILENCE_MS = 2500, MAX_MS = 30_000, NOTHING_MS = 8000;
    /** Silence allowed after a word that cannot end a sentence: the speaker is thinking, not finished. */
    public static final long DANGLING_MS = 5000;
    /** Loud sound with no new words keeps the window open at most this long (a TV must not hold it to the max). */
    public static final long LOUD_HOLD_MS = 4000;
    private static final java.util.Set<String> DANGLING = new java.util.HashSet<>(java.util.Arrays.asList(
            ("and or but to the a an for with of in on at from about my our your his her their some that then so because "
             + "also if when um uh like i we add put set remind me tell").split(" ")));

    private final long silenceMs, maxMs, nothingMs;
    private long t0 = -1, lastActivity = -1, lastWord = -1;
    private boolean speech = false;
    private String lastPartial = "";
    private double noise = -1;

    public VoiceEndpointer() { this(SILENCE_MS, MAX_MS, NOTHING_MS); }

    public VoiceEndpointer(long silenceMs, long maxMs, long nothingMs) {
        this.silenceMs = silenceMs; this.maxMs = maxMs; this.nothingMs = nothingMs;
    }

    /** Starts a new command window at time t (ms). */
    public void start(long t) {
        t0 = t; lastActivity = t; lastWord = t; speech = false; lastPartial = ""; noise = -1;
    }

    /** Has any speech been detected in this window? */
    public boolean heardSpeech() { return speech; }

    /**
     * One audio frame: its RMS (16-bit scale), the recognizer's current partial text, and the time.
     */
    public Verdict feed(double rms, String partial, long t) {
        if (t0 < 0) start(t);
        String p = partial == null ? "" : partial.trim();
        // room noise: slow average of quiet frames, fast to fall
        if (noise < 0) noise = rms;
        else if (rms < noise) noise = noise * 0.7 + rms * 0.3;
        else if (rms < noise * 2) noise = noise * 0.98 + rms * 0.02;
        boolean loud = rms > Math.max(350, noise * 3.0);
        boolean newWords = !p.isEmpty() && !p.equals(lastPartial);
        if (newWords) { speech = true; lastActivity = t; lastWord = t; lastPartial = p; }
        else if (loud && speech && t - lastWord < LOUD_HOLD_MS) lastActivity = t;
        if (t - t0 >= maxMs) return Verdict.MAX_LENGTH;
        if (!speech) return t - t0 >= nothingMs ? Verdict.NOTHING_HEARD : Verdict.CONTINUE;
        long need = dangling(lastPartial) ? Math.max(silenceMs, DANGLING_MS) : silenceMs;
        return t - lastActivity >= need ? Verdict.DONE : Verdict.CONTINUE;
    }

    /** Does the text end on a word that cannot end a sentence? */
    static boolean dangling(String text) {
        String t = text == null ? "" : text.trim().toLowerCase(java.util.Locale.US);
        return !t.isEmpty() && DANGLING.contains(t.substring(t.lastIndexOf(' ') + 1));
    }

    /** RMS of 16-bit samples. */
    public static double rms(short[] b, int n) {
        if (n <= 0) return 0;
        double s = 0;
        for (int i = 0; i < n; i++) s += (double) b[i] * b[i];
        return Math.sqrt(s / n);
    }
}
