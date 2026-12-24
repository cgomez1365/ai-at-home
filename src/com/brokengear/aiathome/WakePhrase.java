package com.brokengear.aiathome;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Wake-phrase rules for the offline (Vosk) listener. Pure Java: unit-tested on a plain JVM.
 * The wake recognizer runs with a tiny grammar: the phrase, its single words as decoys, and "[unk]"
 * for everything else. So "hey" alone or "indigo" alone never wakes it; only the full phrase in order.
 */
public final class WakePhrase {
    private WakePhrase() {}

    public static final String DEFAULT = "hey indigo";

    /** Lowercase letters and spaces, 1..4 words, 3..40 chars; anything else -> DEFAULT. */
    public static String clean(String phrase) {
        if (phrase == null) return DEFAULT;
        String p = phrase.toLowerCase(Locale.US).replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim();
        if (p.length() < 3 || p.length() > 40) return DEFAULT;
        String[] w = p.split(" ");
        if (w.length > 4) return DEFAULT;
        if (w.length == 1 && p.length() < 5) return DEFAULT;   // one short word wakes on everything
        return p;
    }

    /** Vosk grammar JSON: ["hey indigo", "hey", "indigo", "[unk]"]. */
    public static String grammar(String phrase) {
        String p = clean(phrase);
        List<String> items = new ArrayList<>();
        items.add(p);
        for (String w : p.split(" ")) if (!items.contains(w)) items.add(w);
        items.add("[unk]");
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) { if (i > 0) b.append(", "); b.append(Json.quote(items.get(i))); }
        return b.append(']').toString();
    }

    /** The recognized text of a Vosk result ("text") or partial ("partial") JSON. */
    public static String textOf(String voskJson) {
        Map<String, Object> o = Json.obj(voskJson);
        if (o == null) return "";
        String t = Json.str(o, "text");
        if (t == null) t = Json.str(o, "partial");
        return t == null ? "" : t.trim();
    }

    /** Does the text contain the phrase as consecutive whole words? */
    public static boolean heard(String text, String phrase) {
        if (text == null) return false;
        String t = " " + text.toLowerCase(Locale.US).replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim() + " ";
        return t.contains(" " + clean(phrase) + " ");
    }

    /**
     * End time (seconds since the recognizer started) of the phrase's last word, from a Vosk JSON with word
     * timings ("result" or "partial_result" array). -1 when timings are missing or the phrase is not there.
     */
    public static double endSeconds(String voskJson, String phrase) {
        return endOf(voskJson, clean(phrase).split(" "), false);
    }

    /**
     * Like {@link #endSeconds} for the wake NAME alone ("indigo" of "hey indigo"), its LAST occurrence: where the
     * command audio starts for "indigo stop the timer" (no greeting). -1 when timings are missing or it is not there.
     */
    public static double nameEndSeconds(String voskJson, String phrase) {
        return endOf(voskJson, name(phrase).split(" "), true);
    }

    private static double endOf(String voskJson, String[] want, boolean last) {
        Map<String, Object> o = Json.obj(voskJson);
        if (o == null) return -1;
        List<Object> words = Json.list(o, "result");
        if (words.isEmpty()) words = Json.list(o, "partial_result");
        double found = -1;
        for (int i = 0; i + want.length <= words.size(); i++) {
            boolean ok = true;
            for (int k = 0; k < want.length; k++) {
                String w = Json.str(words.get(i + k), "word");
                if (w == null || !w.equalsIgnoreCase(want[k])) { ok = false; break; }
            }
            if (ok) {
                double end = Json.num(words.get(i + want.length - 1), "end");
                found = Double.isNaN(end) ? -1 : end;
                if (!last) return found;
            }
        }
        return found;
    }

    /**
     * Removes the wake phrase (or a close mishearing of it) from the start of a command transcript:
     * "hey indigo whats the weather" -> "whats the weather", "hey in the go what time is it" -> "what time is it".
     */
    public static String stripLeading(String text, String phrase) {
        if (text == null) return "";
        String t = text.trim().replaceAll("\\s+", " ");
        String[] w = t.split(" ");
        String[] p = clean(phrase).split(" ");
        // exact or near match of the phrase words at the start (each word within edit distance ~half its length, 1 for short words)
        int i = 0;
        for (int k = 0; k < p.length && i < w.length; k++) {
            String x = w[i].toLowerCase(Locale.US);
            int tol = p[k].length() <= 3 ? 1 : (p[k].length() + 1) / 2;
            if (CommandRouter.lev(x, p[k]) <= tol) i++;
            else if (k == 0) return t;   // first word does not match: leave the text alone
            else break;
        }
        if (i == 0) return t;
        StringBuilder b = new StringBuilder();
        for (int k = i; k < w.length; k++) { if (b.length() > 0) b.append(' '); b.append(w[k]); }
        return b.toString();
    }

    /** "hey indigo" -> "Indigo", "ok nova" -> "Nova": the name the assistant uses for itself. */
    public static String assistantName(String phrase) {
        String[] w = clean(phrase).split(" ");
        String last = w[w.length - 1];
        return Character.toUpperCase(last.charAt(0)) + last.substring(1);
    }

    /* ---------- one-shot music commands ("indigo skip", "hey indigo pause") ---------- */

    /** What a one-shot does. STOP is not here on purpose: "stop" pauses, so "indigo play" can bring it back. */
    public enum Shot { PAUSE, RESUME, NEXT, PREV, LOUDER, QUIETER, REWIND, OVER, MUTE }

    /** Command words heard right after the wake name, in the order the grammar lists them. */
    static final String[] SHOT_WORDS = {"pause", "stop", "play", "resume", "skip", "next", "next song", "previous", "previous song",
            "volume up", "volume down", "louder", "quieter", "rewind", "start over", "mute"};
    private static final Shot[] SHOT_OF = {Shot.PAUSE, Shot.PAUSE, Shot.RESUME, Shot.RESUME, Shot.NEXT, Shot.NEXT, Shot.NEXT, Shot.PREV, Shot.PREV,
            Shot.LOUDER, Shot.QUIETER, Shot.LOUDER, Shot.QUIETER, Shot.REWIND, Shot.OVER, Shot.MUTE};
    /** Commands that may be followed by unrecognized sound ("[unk]", usually the music itself); the rest must end the text. */
    private static final String[] SHOT_TAIL_OK = {"pause", "skip", "next song", "previous song", "volume up", "volume down", "rewind", "start over", "mute"};
    private static final String[] GREETINGS = {"hey", "ok", "okay", "hi", "hello"};

    /** Wait this long after the wake name for a one-shot word; plain wakes wait only while the text ends with the phrase. */
    public static final long SHOT_WAIT_MS = 1000L;
    /** A one-shot fires once its text has stood still this long (or on Vosk's final result). */
    public static final long SHOT_STABLE_MS = 350L;
    /** A plain "hey indigo" fires once its text has stood still this long (or on the final result). */
    public static final long WAKE_STABLE_MS = 450L;
    /**
     * "indigo play" is also the start of "indigo play ... lithium": it fires only once its text has stood still this
     * long (or on the final result), never on the SHOT_WAIT_MS cap, so a short pause after "play" is not a RESUME.
     */
    public static final long PLAY_STABLE_MS = 800L;

    /** The name without a leading greeting: "hey indigo" -> "indigo", "ok nova" -> "nova", "magic lantern" -> "magic lantern". */
    public static String name(String phrase) {
        String p = clean(phrase);
        String[] w = p.split(" ");
        if (w.length > 1) for (String g : GREETINGS) if (w[0].equals(g)) return p.substring(g.length() + 1);
        return p;
    }

    /**
     * The live wake grammar: {@link #grammar} plus "&lt;name&gt; &lt;command&gt;" and "&lt;phrase&gt; &lt;command&gt;" items, so
     * "indigo skip" is recognized by the tiny wake recognizer itself. The command words are NOT single items, so
     * "skip" or "pause" alone (song lyrics) can only come out as [unk].
     */
    public static String wakeGrammar(String phrase) {
        String p = clean(phrase);
        String n = name(p);
        List<String> items = new ArrayList<>();
        items.add(p);
        for (String w : p.split(" ")) if (!items.contains(w)) items.add(w);
        for (String c : SHOT_WORDS) {
            String a = n + " " + c;
            if (!items.contains(a)) items.add(a);
            String b = p + " " + c;
            if (!items.contains(b)) items.add(b);
        }
        items.add("[unk]");
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) { if (i > 0) b.append(", "); b.append(Json.quote(items.get(i))); }
        return b.append(']').toString();
    }

    private static String[] words(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.US).replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim();
        return t.isEmpty() ? new String[0] : t.split(" ");
    }

    /** Index just past the LAST occurrence of `want` as consecutive words in w, or -1. */
    private static int after(String[] w, String[] want) {
        for (int i = w.length - want.length; i >= 0; i--) {
            boolean ok = true;
            for (int k = 0; k < want.length; k++) if (!w[i + k].equals(want[k])) { ok = false; break; }
            if (ok) return i + want.length;
        }
        return -1;
    }

    /** Does the text contain the wake name ("indigo")? Used to duck the music before the phrase is confirmed. */
    public static boolean mentionsName(String text, String phrase) {
        return after(words(text), name(phrase).split(" ")) >= 0;
    }

    /**
     * How many times the wake name shows up in the text. The listener closes a one-shot window that came to nothing
     * and opens a new one only when the count goes up (a NEW "indigo"), not on the stale one still in the partial.
     */
    public static int nameCount(String text, String phrase) {
        String[] w = words(text), want = name(phrase).split(" ");
        int n = 0;
        for (int i = 0; i + want.length <= w.length; i++) {
            boolean ok = true;
            for (int k = 0; k < want.length; k++) if (!w[i + k].equals(want[k])) { ok = false; break; }
            if (ok) { n++; i += want.length - 1; }
        }
        return n;
    }

    /** Is the name followed by a command's first word ("indigo stop [unk]", "indigo play [unk]")? */
    private static boolean nameThenCommand(String[] w, String phrase) {
        int j = after(w, name(phrase).split(" "));
        if (j < 0 || j >= w.length) return false;
        for (String c : SHOT_WORDS) if (c.split(" ")[0].equals(w[j])) return true;
        return false;
    }

    /** The one-shot is a bare "play" ("indigo play", nothing after it). */
    private static boolean isBarePlay(String[] w, String phrase) {
        int j = after(w, name(phrase).split(" "));
        return j >= 0 && j == w.length - 1 && w[j].equals("play");
    }

    /**
     * A one-shot command right after the wake name: "indigo skip", "hey indigo pause", "[unk] indigo next song".
     * The command must end the text ("indigo play lithium" is NOT a one-shot: it goes to the full command path);
     * only pause / skip / next song / previous song may be followed by [unk]. null = none.
     */
    public static Shot oneShot(String text, String phrase) {
        String[] w = words(text);
        int j = after(w, name(phrase).split(" "));
        if (j < 0 || j >= w.length) return null;
        // longest command first ("next song" before "next")
        Shot best = null;
        int bestLen = 0;
        for (int k = 0; k < SHOT_WORDS.length; k++) {
            String[] c = SHOT_WORDS[k].split(" ");
            if (j + c.length > w.length || c.length <= bestLen) continue;
            boolean ok = true;
            for (int m = 0; m < c.length; m++) if (!w[j + m].equals(c[m])) { ok = false; break; }
            if (!ok) continue;
            int end = j + c.length;
            boolean tailOk = true;
            for (int m = end; m < w.length; m++) if (!w[m].equals("unk")) { tailOk = false; break; }
            if (!tailOk) continue;
            if (end < w.length) {
                boolean allowed = false;
                for (String s : SHOT_TAIL_OK) if (s.equals(SHOT_WORDS[k])) allowed = true;
                if (!allowed) continue;
            }
            best = SHOT_OF[k];
            bestLen = c.length;
        }
        // starting music takes the whole phrase ("hey indigo play"): noise that sounds like "indigo play" must not
        if (best == Shot.RESUME && !greeted(text, phrase)) return null;
        return best;
    }

    private static final java.util.Set<String> SHORT_REPLIES = new java.util.HashSet<>(java.util.Arrays.asList(
            "yes", "no", "yeah", "yep", "nope", "okay", "ok", "sure", "cancel", "undo", "confirm", "tomorrow", "today",
            "mute", "unmute", "rewind", "louder", "quieter", "softer", "pause", "stop", "skip", "next", "resume", "previous",
            "shuffle", "brighter", "dimmer", "hush"));
    private static final java.util.Set<String> GOODBYES = new java.util.HashSet<>(java.util.Arrays.asList(
            "thanks", "thank you", "thank you indigo", "thanks indigo", "that's all", "thats all", "that is all",
            "never mind", "nevermind", "no thanks", "no thank you", "goodbye", "bye", "stop listening"));

    /**
     * Heard without the wake phrase, right after a reply: is it worth acting on? Two words or a short answer;
     * a lone stray word is room noise, and a goodbye just ends the listening.
     */
    public static boolean followUpWorthHearing(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.US).replaceAll("[^a-z' ]", " ").replaceAll("\\s+", " ").trim();
        if (t.isEmpty() || GOODBYES.contains(t)) return false;
        return t.indexOf(' ') >= 0 || SHORT_REPLIES.contains(t);
    }

    /** One stray word after a wake ("The") is room noise, not a question. */
    public static boolean isStray(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.US).replaceAll("[^a-z ]", " ").trim();
        return t.matches("the|a|an|and|to|of|uh|um|huh|oh|so|hmm|you");
    }

    /** The router text a one-shot runs as (CommandRouter maps each to the music command). */
    public static String shotText(Shot s) {
        switch (s) {
            case PAUSE: return "pause the music";
            case RESUME: return "resume the music";
            case NEXT: return "skip the song";
            case LOUDER: return "volume up";
            case QUIETER: return "volume down";
            case REWIND: return "rewind";
            case OVER: return "start over";
            case MUTE: return "mute";
            default: return "previous song";
        }
    }

    public enum Verdict { WAIT, WAKE, SHOT, NONE }

    /**
     * What the wake recognizer's current text means. Pure, so the timing is unit-tested.
     * @param fin       Vosk returned a final result (the utterance ended)
     * @param stillMs   how long the text has been unchanged
     * @param openMs    how long since the wake name first showed up in this utterance
     * WAKE = the plain phrase, or the name + a command word + more (the command phase follows), SHOT = {@link #oneShot} is the command,
     * WAIT = a one-shot word may still come, NONE = nothing to do.
     */
    public static Verdict judge(String text, String phrase, boolean fin, long stillMs, long openMs) {
        return judge(text, phrase, fin, stillMs, openMs, false);
    }

    /** Was the whole phrase ("hey indigo") said, not just the name? */
    public static boolean greeted(String text, String phrase) {
        return after(words(text), clean(phrase).split(" ")) >= 0;
    }

    /**
     * active = the music is playing or an alarm is ringing. Only then does the bare name act ("indigo pause"):
     * otherwise it is room noise more often than not, and the whole phrase is required.
     */
    public static Verdict judge(String text, String phrase, boolean fin, long stillMs, long openMs, boolean active) {
        Shot s = oneShot(text, phrase);
        if (s != null && !active && !greeted(text, phrase)) s = null;
        String[] w = words(text);
        if (s != null) {
            if (fin) return Verdict.SHOT;
            if (isBarePlay(w, phrase)) return stillMs >= PLAY_STABLE_MS ? Verdict.SHOT : Verdict.WAIT;
            return stillMs >= SHOT_STABLE_MS || openMs >= SHOT_WAIT_MS ? Verdict.SHOT : Verdict.WAIT;
        }
        int j = after(w, clean(phrase).split(" "));
        if (j < 0) {
            // "indigo stop [unk]" / "indigo next [unk]" / "indigo play [unk]": a command word, then more (the rest of
            // the request, or the music itself). Not a one-shot, but never dropped: the full command path hears it.
            if (active && nameThenCommand(w, phrase)) return Verdict.WAKE;
            if (fin || openMs >= SHOT_WAIT_MS || !mentionsName(text, phrase)) return Verdict.NONE;
            return Verdict.WAIT;   // "indigo" so far: "indigo skip" may follow
        }
        if (fin || j < w.length) return Verdict.WAKE;   // something other than a command follows: the full command path
        return stillMs >= WAKE_STABLE_MS || openMs >= SHOT_WAIT_MS ? Verdict.WAKE : Verdict.WAIT;
    }
}
