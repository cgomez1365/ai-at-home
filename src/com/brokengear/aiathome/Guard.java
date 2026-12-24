package com.brokengear.aiathome;

import java.util.Locale;
import java.util.regex.Pattern;

/** A small model may talk, but it may not claim it did something. Code decides what really ran. */
public final class Guard {
    private Guard() {}

    /** True when the user's words read like a request to DO something (used to stop a talk-only model from sounding done). */
    public static boolean looksLikeRequest(String userText) {
        String u = userText == null ? "" : userText.toLowerCase(Locale.US);
        if (u.matches("(?s)^\\s*(what|when|why|how|who|where|which|is|are|do|does|did|tell me|explain)\\b.*")) return false;
        return u.matches("(?s).*\\b(skip|next song|play|pause|resume|stop|turn (?:it|the music|the volume) (?:up|down)|louder|quieter|set|cancel|"
                + "wake me|remind|reminder|add|put|start|delete|remove|alarm|timer)\\b.*");
    }

    private static final Pattern CLAIMS_DONE = Pattern.compile(
            "(?is).*\\b(skipp(?:ed|ing)|playing|paused|resumed|stopped|turned|set (?:an?|the|your|for)|(?:reminder|alarm|timer) (?:is |has been )?set|"
            + "i(?:'ve| have) (?:set|added|cancel)|i(?:'ll| will) remind|added|cancel(?:l)?ed|done|sure, ?let'?s)\\b.*");

    /** True when a talk-only answer words itself as if something had been done. */
    public static boolean claimsDone(String reply) {
        return reply != null && CLAIMS_DONE.matcher(reply).matches();
    }

    /** What to show for a model reply, given that no action ran. */
    public static String honest(String asked, String reply) {
        return looksLikeRequest(asked) && claimsDone(reply)
                ? "I couldn't do that, so nothing was changed." : reply;
    }
}
