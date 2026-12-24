package com.brokengear.aiathome;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic phrase matcher: what was said becomes a command, with no model involved. Pure Java (java.util only) so it runs and is
 * unit-tested on a plain JVM. The app executes the returned Command.
 */
public final class CommandRouter {

    public enum Type { ALARM, TIMER, REMIND, TIME, CANCEL, HELP, UNKNOWN,
        PLAY, MUSIC_SHUFFLE, MUSIC_PAUSE, MUSIC_RESUME, MUSIC_STOP, MUSIC_NEXT, MUSIC_PREV, NOW_PLAYING,
        /** "play it again" / "replay this song" / "start the song over": the CURRENT song from 0:00 (not the previous one). */
        MUSIC_RESTART,
        /** "how long is left on the timer": reads the running timers (never sets one). */
        TIMER_QUERY,
        /** "what alarms do I have", "when is my alarm": reads the stored alarms/reminders. label = alarm|reminder|null (all). */
        ALARM_QUERY,
        /** "turn it up" / "turn it down" / "volume 40": label = "up" | "down" | "<percent 0..100>". */
        MUSIC_VOLUME,
        /** label = seconds to jump, "-15" or "15". */
        MUSIC_SEEK,
        /** label = "on" | "off": the phone's media sound. */
        SOUND_MUTE,
        /** label = up | down | auto | percent: this screen. */
        BRIGHTNESS }

    public static final class Command {
        public Type type;
        /**
         *
         * CANCEL: which one ("next", "6:30", "pasta"), null = by kind. PLAY: "shuffle" when "shuffle X" was said.
         */
        public String target;
        /** ALARM / TIMER / REMIND: absolute fire time in epoch millis. */
        public long at;
        /**
         * REMIND: what to remind; TIMER: "N minutes"; ALARM: "7:30 AM". CANCEL: "alarm"|"timer"|"reminder"|null=all.
         * PLAY: the cleaned search query (filler and "by" removed, number words kept). MUSIC_VOLUME: up|down|percent.
         */
        public String label;
        /** Set when a time/duration was expected but could not be read. */
        public String error;
        /** CANCEL: always ask before doing it (a model asked to clear several things). */
        public boolean confirm;
        public final String raw;

        Command(Type t, String raw) { this.type = t; this.raw = raw; }

        @Override public String toString() {
            return type + "{target=" + target + ", at=" + at + ", label=" + label + ", error=" + error + "}";
        }
    }

    public static final String HELP_TEXT =
            "I can do: set an alarm for 6:30 tomorrow morning, set a timer for 10 minutes, how long is left on the timer, "
            + "what alarms do I have, remind me to <thing> at 5 pm or in 20 minutes, cancel the 6:30 alarm, what time is it. "
            + "Music: play <song or artist>, play some music, shuffle <artist>, skip, next song, go back, pause, resume, "
            + "turn it up or down, mute, rewind, brightness up or down, stop the music, what's playing.";

    private CommandRouter() {}

    /* ======================= parse ======================= */

    public static Command parse(String input, long nowMillis, TimeZone tz) {
        String raw = input == null ? "" : input;
        String s = normalize(raw);
        Command c;
        if (s.isEmpty()) return new Command(Type.UNKNOWN, raw);

        if ((c = matchHelp(s, raw)) != null) return c;
        if ((c = matchCancel(s, raw)) != null) return c;
        if ((c = matchQuery(s, raw)) != null) return c;
        if ((c = matchMusic(s, raw)) != null) return c;
        if ((c = matchRemind(s, raw, nowMillis, tz)) != null) return c;
        if ((c = matchTimer(s, raw, nowMillis)) != null) return c;
        if ((c = matchAlarm(s, raw, nowMillis, tz)) != null) return c;
        if ((c = matchTime(s, raw)) != null) return c;
        return new Command(Type.UNKNOWN, raw);
    }

    private static final Pattern POLITE_HEAD = Pattern.compile(
            "^(?:(?:hey|ok|okay|please|indigo|um|uh|just|oh)\\s+|(?:can|could|would|will) you (?:please )?|"
            + "go ahead and |i want you to |i need you to |lets |let s )+");
    private static final Pattern POLITE_TAIL = Pattern.compile("(?: please| for me| thanks| thank you| thank you very much)+$");

    /**
     * Lowercase, unify a.m./p.m., drop punctuation except ':' , apostrophes and a decimal point between digits
     * ("1.5 minutes" stays 1.5), strip polite fillers, words-to-digits.
     */
    static String normalize(String in) {
        String s = in.toLowerCase(Locale.US).trim();
        s = s.replaceAll("\\ba\\.\\s?m\\.?", "am").replaceAll("\\bp\\.\\s?m\\.?", "pm");
        s = s.replace('\u2019', '\'').replace('\u2018', '\'');
        s = s.replaceAll("o'\\s?clock", "oclock");
        s = s.replaceAll("(\\d)\\.(\\d)", "$1\u0001$2");   // keep decimals through the punctuation strip
        s = s.replaceAll("[^a-z0-9:' \u0001]", " ");
        s = s.replace('\u0001', '.');
        s = s.replace("'", "");                       // what's -> whats
        s = s.replaceAll("\\s+", " ").trim();
        s = POLITE_HEAD.matcher(s).replaceAll("");
        s = POLITE_TAIL.matcher(s).replaceAll("");
        s = wordsToDigits(s);
        // "7:30am" / "7am" -> "7:30 am" / "7 am"
        s = s.replaceAll("(\\d)(am|pm)\\b", "$1 $2");
        return s.trim();
    }

    private static final Map<String, Integer> NUM = new HashMap<>();
    static {
        String[] ones = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
                "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"};
        for (int i = 0; i < ones.length; i++) NUM.put(ones[i], i);
        String[] tens = {"twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"};
        for (int i = 0; i < tens.length; i++) NUM.put(tens[i], (i + 2) * 10);
    }

    /** "twenty five" -> 25, "ninety" -> 90. Leaves "a"/"an" alone (handled in durations). */
    static String wordsToDigits(String s) {
        String[] w = s.split(" ");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < w.length; i++) {
            Integer v = NUM.get(w[i]);
            if (v != null) {
                if (v >= 20 && v % 10 == 0 && i + 1 < w.length) {
                    Integer u = NUM.get(w[i + 1]);
                    if (u != null && u > 0 && u < 10) { v += u; i++; }
                }
                out.append(v);
            } else {
                // "twenty-five" already split by punctuation strip
                out.append(w[i]);
            }
            out.append(' ');
        }
        return out.toString().trim();
    }

    /* ---------- individual matchers ---------- */

    private static Command matchHelp(String s, String raw) {
        if (s.matches("(help|what can you do|commands|what do you do|how do i use (this|you))( .*)?")
                && !s.startsWith("help me ")) return new Command(Type.HELP, raw);
        return null;
    }

    private static final Pattern CANCEL = Pattern.compile(
            "^(cancel|clear|delete|remove|stop|turn off|dismiss)( all| my| the| every)*( (alarm|alarms|timer|timers|reminder|reminders|everything))?$");
    /** One named item: "cancel the 6:30 alarm", "cancel my alarm for 7 am", "cancel the next timer", "delete the pasta timer". */
    private static final Pattern CANCEL_ONE = Pattern.compile(
            "^(?:cancel|clear|delete|remove|stop|turn off|dismiss|disable|get rid of|kill)(?: (?:my|the|that|this))?(?: (.+?))? "
            + "(alarm|timer|reminder)(?: (?:for|at|set for|that goes off at|to|about|called) (.+))?$");

    private static Command matchCancel(String s, String raw) {
        Matcher m = CANCEL.matcher(s);
        if (m.matches()) {
            if (m.group(4) == null && !s.matches("^(cancel|clear) all$")) return null;
            Command c = new Command(Type.CANCEL, raw);
            String k = m.group(4);
            if (k == null || k.equals("everything")) c.label = null;
            else if (k.startsWith("alarm")) c.label = "alarm";
            else if (k.startsWith("timer")) c.label = "timer";
            else c.label = "reminder";
            return c;
        }
        m = CANCEL_ONE.matcher(s);
        if (!m.matches()) return null;
        String which = m.group(3) != null ? m.group(3) : m.group(1);
        if (which == null || which.trim().isEmpty()) return null;
        which = which.trim();
        if (which.matches("^(?:all|every|all the|all my|all of the|all of my)$")) return null;
        Command c = new Command(Type.CANCEL, raw);
        c.label = m.group(2);
        c.target = which.matches("^(?:next|first|upcoming|soonest)$") ? "next" : which;
        return c;
    }

    /* ---------- read-only queries about alarms / timers ---------- */

    private static final Pattern Q_LEAD = Pattern.compile(
            "^(?:how|whats|what|when|whens|is|are|has|have|do|does|did|any|check|show|tell me|list|read|which|time|whats left)\\b.*");
    private static final Pattern Q_NOT = Pattern.compile(
            ".*\\b(?:should|would|could|why|how do|how to|how does|best|recommend|good time|ideal|explain)\\b.*");
    private static final Pattern LEFT_ONLY = Pattern.compile(
            "^(?:how (?:long|much time|much longer|many minutes)(?: is| s)? (?:left|remaining|to go)(?: on it)?"
            + "|how long until (?:its|it is|it s) (?:done|up|over|finished)|(?:whats|what is) left|time left|time remaining)$");

    /** "how long is left on the timer", "is the timer done", "what alarms do I have", "when is my alarm". */
    private static Command matchQuery(String s, String raw) {
        if (LEFT_ONLY.matcher(s).matches()) return new Command(Type.TIMER_QUERY, raw);
        boolean timer = s.matches(".*\\b(?:timers?|countdowns?)\\b.*");
        boolean alarm = s.matches(".*\\balarms?\\b.*");
        boolean rem = s.matches(".*\\breminders?\\b.*");
        if (!timer && !alarm && !rem) return null;
        boolean bare = s.matches("^(?:my |the |all )?(?:alarms|timers|reminders)(?: list)?$");
        if (!bare && (!Q_LEAD.matcher(s).matches() || Q_NOT.matcher(s).matches())) return null;
        if (timer && !alarm && !rem) return new Command(Type.TIMER_QUERY, raw);
        Command c = new Command(Type.ALARM_QUERY, raw);
        c.label = timer || (alarm && rem) ? null : alarm ? "alarm" : "reminder";
        return c;
    }

    /** True for a read-only alarm/timer/reminder question (for a second parser to leave alone). */
    public static boolean isReminderQuery(String normalized) {
        if (normalized == null) return false;
        Command c = matchQuery(normalized, normalized);
        return c != null;
    }

    /* ---------- music (the speaker) ---------- */

    private static final String NOUN = "(?:songs?|tracks?|tunes?|ones?|1|things?|music)";
    private static final Pattern MUSIC_PLAY = Pattern.compile(
            "^(?:play|put on|queue up|queue|listen to|i want to hear|i want to listen to|i wanna hear|i wanna listen to|"
            + "let me hear|lets hear|can i hear|throw on|spin)(?: me| us| for me| for us)? (.+)$");
    // A "play X" whose X is just a word for music means shuffle, not a track called "music".
    private static final Pattern GENERIC_MUSIC =
            Pattern.compile("^(?:some |something |a |any |random |the |my |good |nice )*(music|songs?|tunes?|jams?|stuff|playlist|something|anything)$");
    private static final Pattern MUSIC_SHUFFLE_P = Pattern.compile(
            "^(?:shuffle(?: (?:all|everything|it up|the music|my music|the songs|my songs|music|songs|all songs|all music|all the music|my library|the library))?"
            + "|put on (?:some )?music|music|music please|mix it up|random (?:music|songs?)|play anything)$");
    private static final Pattern SHUFFLE_X = Pattern.compile("^shuffle (?:some |songs by |music by |the songs by )?(.+)$");
    private static final Pattern MUSIC_PAUSE_P = Pattern.compile(
            "^pause(?: (?:the|this|that))?(?: (?:music|songs?|track|playback|it))?(?: for a (?:sec|second|moment|minute|bit))?$");
    private static final Pattern MUSIC_RESUME_P = Pattern.compile(
            "^(?:resume|unpause|continue|keep playing|keep going|play|start playing|play it|start the music|start (?:the )?music again"
            + "|play (?:the )?music again|resume (?:the )?(?:music|song|playback|playing|it)|continue (?:the )?(?:music|song|playing|playback)"
            + "|unpause (?:the )?(?:music|song|it)|turn (?:the )?music (?:back )?on)$");
    private static final Pattern MUSIC_STOP_P = Pattern.compile(
            "^(?:stop|stop (?:the |this |that )?(?:music|songs?|track|playback|playing|it)|stop playing(?: (?:the )?music| it)?"
            + "|turn off (?:the )?music|turn (?:the )?music off|music off|kill the music|enough music|no more music|silence the music)$");
    private static final Pattern[] MUSIC_NEXT_P = {
            Pattern.compile("^(?:skip|next|forward|change|switch)(?: (?:to|ahead|forward|past|over|on))?(?: (?:the|this|that|a|it|another|to the|over))*"
                    + "(?: (?:next|other|different|new))?(?: " + NOUN + ")?(?: (?:now|already|please))*$"),
            Pattern.compile("^(?:go to|go|play|put on|move to|move on to|jump to|on to|onto|lets go to)(?: the)? (?:next|following)(?: " + NOUN + ")?$"),
            Pattern.compile("^(?:another|a different|different|a new|some other) " + NOUN + "$"),
            Pattern.compile("^(?:play|put on) (?:another|a different|something else|something different|some other|a new)(?: " + NOUN + ")?$"),
            Pattern.compile("^(?:i (?:dont|do not) (?:like|want) (?:this|that|the) (?:song|track|one|1)(?: anymore)?|not this (?:one|1|song)|i hate this song|this song (?:sucks|is bad|is boring))$"),
    };
    private static final Pattern[] MUSIC_PREV_P = {
            Pattern.compile("^(?:go back|back|previous|prev|last)(?: (?:a|one|1|to|to the))?(?: (?:the|that|this))?(?: (?:previous|last|prior))?(?: " + NOUN + ")?$"),
            Pattern.compile("^(?:play|put on|go to)(?: the)? (?:previous|last|prior)(?: " + NOUN + ")?$"),
            Pattern.compile("^play the last song again$"),
    };
    private static final Pattern MUSIC_RESTART_P = Pattern.compile(
            "^(?:play (?:it|that|this|that song|this song|the song|this track|this one|this 1|that 1) again|play that back|play again|replay(?: (?:it|this|that|the song|this song|the track|this track))?"
            + "|(?:one|1) more time|restart(?: (?:it|the song|this song|the track|this track))?|start (?:it|that|that song|the song|this song|the track|this one) (?:over|again|from the (?:top|beginning|start))"
            + "|(?:play it |start it |take it |start |play the song |play this song )?from the (?:top|beginning|start)|(?:go )?back to the (?:beginning|start)(?: of the song)?"
            + "|rewind (?:it|the song|this song) to the (?:start|beginning)|start (?:over|again))$");
    private static final Pattern VOL_UP = Pattern.compile(
            "^(?:(?:turn|crank|pump|bring) (?:it|this|that|the music|the volume|the song|music|volume|the sound|me) up(?: a (?:bit|little|lot|notch|little bit))?"
            + "|turn up (?:the )?(?:music|volume|song|sound|it)(?: a (?:bit|little|lot|little bit))?|(?:volume|sound) up|(?:a (?:bit|little|little bit) )?louder"
            + "|make it louder|(?:raise|increase|up) (?:the )?(?:volume|sound)|crank it|more volume|i cant hear (?:it|the music|that|the song))$");
    private static final Pattern VOL_DOWN = Pattern.compile(
            "^(?:(?:turn|bring) (?:it|this|that|the music|the volume|the song|music|volume|the sound) down(?: a (?:bit|little|lot|notch|little bit))?"
            + "|turn down (?:the )?(?:music|volume|song|sound|it)(?: a (?:bit|little|lot|little bit))?|(?:volume|sound) down"
            + "|(?:a (?:bit|little|little bit) )?(?:quieter|softer|lower)|make it (?:quieter|softer|lower)|(?:lower|decrease|reduce) (?:the )?(?:volume|sound|music)"
            + "|less volume|(?:its|thats|it is|that is|the music is) (?:too|way too|a bit too|a little too) loud|too loud)$");
    private static final Pattern VOL_SET = Pattern.compile(
            "^(?:set |turn |change |put )?(?:the )?(?:volume|sound)(?: level)? (?:to |at )?(\\d{1,3})(?: percent| %)?$");
    private static final Pattern REWIND_P = Pattern.compile(
            "^(?:rewind|rewind (?:it|that|this|the song|a (?:bit|little|little bit))|(?:go |jump |skip )back (?:a (?:bit|little|little bit)|\\d{1,3} seconds?)|rewind \\d{1,3} seconds?)$");
    private static final Pattern FORWARD_P = Pattern.compile(
            "^(?:fast forward(?: (?:it|a (?:bit|little|little bit)|\\d{1,3} seconds?))?|(?:jump|go) (?:ahead|forward)(?: (?:a (?:bit|little|little bit)|\\d{1,3} seconds?))?|skip (?:ahead|forward) (?:a (?:bit|little|little bit)|\\d{1,3} seconds?))$");
    private static final Pattern MUTE_P = Pattern.compile(
            "^(?:mute|mute (?:it|that|the music|the sound|the volume|yourself|the phone)|sound off|(?:turn )?(?:the )?sound off|be quiet|quiet please)$");
    private static final Pattern UNMUTE_P = Pattern.compile(
            "^(?:un ?mute(?: (?:it|that|the music|the sound|the volume|yourself|the phone))?|sound (?:back )?on|(?:turn )?(?:the )?sound (?:back )?on)$");
    private static final Pattern BRIGHT_UP = Pattern.compile(
            "^(?:brightness up|brighter|make (?:it|the screen) brighter|(?:turn |bring )?(?:the )?brightness up|turn up (?:the )?(?:brightness|screen)"
            + "|(?:increase|raise) (?:the )?brightness|(?:the )?screen (?:is )?too dark|too dark)$");
    private static final Pattern BRIGHT_DOWN = Pattern.compile(
            "^(?:brightness down|dimmer|darker|dim|dim (?:the )?(?:screen|lights?|display)|make (?:it|the screen) (?:dimmer|darker)|(?:turn |bring )?(?:the )?brightness down"
            + "|turn down (?:the )?(?:brightness|screen)|(?:lower|decrease|reduce) (?:the )?brightness|(?:the )?screen (?:is )?too bright|too bright)$");
    private static final Pattern BRIGHT_AUTO = Pattern.compile("^(?:brightness (?:auto|normal|automatic)|(?:auto|automatic|normal) brightness)$");
    private static final Pattern BRIGHT_SET = Pattern.compile(
            "^(?:set |turn |change |put )?(?:the )?(?:screen )?brightness(?: level)? (?:to |at )?(\\d{1,3})(?: percent| %)?$");

    private static Command labelled(Type t, String raw, String label) {
        Command c = new Command(t, raw);
        c.label = label;
        return c;
    }

    /** Sound, seeking and the screen. */
    private static Command matchDevice(String s, String raw) {
        if (MUTE_P.matcher(s).matches()) return labelled(Type.SOUND_MUTE, raw, "on");
        if (UNMUTE_P.matcher(s).matches()) return labelled(Type.SOUND_MUTE, raw, "off");
        if (REWIND_P.matcher(s).matches() || FORWARD_P.matcher(s).matches()) {
            Matcher n = Pattern.compile("(\\d{1,3}) seconds?").matcher(s);
            int secs = n.find() ? Math.max(1, Integer.parseInt(n.group(1))) : 15;
            return labelled(Type.MUSIC_SEEK, raw, String.valueOf(REWIND_P.matcher(s).matches() ? -secs : secs));
        }
        if (BRIGHT_UP.matcher(s).matches()) return labelled(Type.BRIGHTNESS, raw, "up");
        if (BRIGHT_DOWN.matcher(s).matches()) return labelled(Type.BRIGHTNESS, raw, "down");
        if (BRIGHT_AUTO.matcher(s).matches()) return labelled(Type.BRIGHTNESS, raw, "auto");
        Matcher b = BRIGHT_SET.matcher(s);
        if (b.matches()) return labelled(Type.BRIGHTNESS, raw, String.valueOf(Math.max(1, Math.min(100, Integer.parseInt(b.group(1))))));
        return null;
    }

    private static final Pattern NOW_PLAYING_P = Pattern.compile(
            "^(?:now playing|whats playing(?: now| right now)?|what is playing(?: now| right now)?|whats this song(?: called)?|what song is (?:this|that|playing)"
            + "|what is this song(?: called)?|whats this(?: called)?|who is (?:this|singing|playing)|who sings (?:this|that)(?: song)?|whats the name of (?:this|that) song"
            + "|what am i listening to|which song is this|what song (?:are you playing|is on)|whos singing)$");
    /** Words that mean the "query" was really a direction (play the next one / play it again). */
    private static final Pattern Q_NEXT = Pattern.compile("^(?:the )?(?:next|following)(?: " + NOUN + ")?$");
    private static final Pattern Q_PREV = Pattern.compile("^(?:the )?(?:previous|last|prior)(?: " + NOUN + ")?$");
    private static final Pattern Q_RESUME = Pattern.compile("^(?:it|this|that|music again|the music|my music)$");

    private static boolean any(Pattern[] ps, String s) {
        for (Pattern p : ps) if (p.matcher(s).matches()) return true;
        return false;
    }

    private static Command matchMusic(String s, String raw) {
        Command device = matchDevice(s, raw);
        if (device != null) return device;
        if (MUSIC_SHUFFLE_P.matcher(s).matches()) return new Command(Type.MUSIC_SHUFFLE, raw);
        if (MUSIC_PAUSE_P.matcher(s).matches()) return new Command(Type.MUSIC_PAUSE, raw);
        if (MUSIC_STOP_P.matcher(s).matches()) return new Command(Type.MUSIC_STOP, raw);
        if (MUSIC_RESUME_P.matcher(s).matches()) return new Command(Type.MUSIC_RESUME, raw);
        if (any(MUSIC_NEXT_P, s)) return new Command(Type.MUSIC_NEXT, raw);
        if (MUSIC_RESTART_P.matcher(s).matches()) return new Command(Type.MUSIC_RESTART, raw);
        if (any(MUSIC_PREV_P, s)) return new Command(Type.MUSIC_PREV, raw);
        if (NOW_PLAYING_P.matcher(s).matches()) return new Command(Type.NOW_PLAYING, raw);
        Matcher v;
        if (VOL_UP.matcher(s).matches()) { Command c = new Command(Type.MUSIC_VOLUME, raw); c.label = "up"; return c; }
        if (VOL_DOWN.matcher(s).matches()) { Command c = new Command(Type.MUSIC_VOLUME, raw); c.label = "down"; return c; }
        if ((v = VOL_SET.matcher(s)).matches()) {
            int n = Integer.parseInt(v.group(1));
            boolean pct = s.matches(".*(?:percent|%)$") || n > 10;
            Command c = new Command(Type.MUSIC_VOLUME, raw);
            c.label = String.valueOf(Math.max(0, Math.min(100, pct ? n : n * 10)));
            return c;
        }
        Matcher sx = SHUFFLE_X.matcher(s);
        if (sx.matches()) {
            String q = musicQuery(raw);
            if (q.isEmpty() || GENERIC_MUSIC.matcher(q).matches()) return new Command(Type.MUSIC_SHUFFLE, raw);
            Command c = new Command(Type.PLAY, raw);
            c.label = q;
            c.target = "shuffle";
            return c;
        }
        Matcher m = MUSIC_PLAY.matcher(s);
        if (m.matches()) {
            String body = m.group(1).trim();
            if (body.matches(".*\\b(?:alarm|timer|reminder|briefing)s?\\b.*")) return null;
            String q = musicQuery(raw);
            if (q.isEmpty() || GENERIC_MUSIC.matcher(q).matches() || GENERIC_MUSIC.matcher(body).matches())
                return new Command(Type.MUSIC_SHUFFLE, raw);
            if (Q_NEXT.matcher(q).matches()) return new Command(Type.MUSIC_NEXT, raw);
            if (Q_PREV.matcher(q).matches()) return new Command(Type.MUSIC_PREV, raw);
            if (Q_RESUME.matcher(q).matches()) return new Command(Type.MUSIC_RESUME, raw);
            Command c = new Command(Type.PLAY, raw);
            c.label = q;
            return c;
        }
        return null;
    }

    /** True when the (normalized) phrase is a music command (for a second parser to leave alone). */
    public static boolean isMusicCommand(String normalized) {
        return normalized != null && !normalized.isEmpty() && matchMusic(normalized, normalized) != null;
    }

    private static final Pattern Q_HEAD = Pattern.compile(
            "^(?:(?:hey|ok|okay|indigo|please|just|um|uh|oh|so)\\s+|(?:can|could|would|will) you (?:please )?|go ahead and |i want you to |"
            + "i need you to |lets |let's )+");
    private static final Pattern Q_VERB = Pattern.compile(
            "^(?:play|put on|queue up|queue|listen to|shuffle|throw on|spin|(?:i want to|i wanna|we want to|let me|lets|let's|can i) (?:hear|listen to))\\s+");
    private static final Pattern Q_LEAD_FILLER = Pattern.compile(
            "^(?:me|us|for me|for us|some|any|a few|a couple of|a little|a bit of|a little bit of|the|my|that|this|some of the|more)\\s+");
    private static final Pattern Q_KIND = Pattern.compile(
            "^(?:songs?|tracks?|music|tunes|album|record|something|anything|stuff|everything|the song|the track|the album)"
            + "(?:\\s+(?:called|named|titled|by|from|off of|off|of))?\\s+");
    private static final Pattern Q_TAIL = Pattern.compile(
            "\\s+(?:songs?|music|tracks?|tunes|please|for me|now|right now|on the speaker|on the tablet|thanks|thank you|on repeat|for us)$");

    /**
     * The search words of a "play ..." phrase, from the RAW text (so number words, apostrophes and accents survive):
     * "Can you play some songs by Sleep Token please" -> "sleep token"; "play coma white by marilyn manson" ->
     * "coma white marilyn manson"; "play the song halloween" -> "halloween"; "play L.M.F.A.O." -> "lmfao".
     * The music searcher does the fuzzy, any-order matching; this only removes words that are never in a title.
     */
    public static String musicQuery(String raw) {
        if (raw == null) return "";
        String q = raw.toLowerCase(Locale.US).replace('\u2019', '\'').replace('\u2018', '\'');
        // dotted acronyms: "l.m.f.a.o." -> "lmfao"
        Matcher ac = Pattern.compile("\\b(?:\\p{L}\\.){2,}\\p{L}?\\.?").matcher(q);
        StringBuffer sb = new StringBuffer();
        while (ac.find()) ac.appendReplacement(sb, Matcher.quoteReplacement(ac.group().replace(".", "")));
        ac.appendTail(sb);
        q = sb.toString();
        q = q.replaceAll("[^\\p{L}\\p{N}'&\\- ]", " ").replaceAll("\\s+", " ").trim();
        q = q.replaceAll("^(?:hey )?indigo\\s+", "");
        String prev;
        do {
            prev = q;
            q = Q_HEAD.matcher(q).replaceAll("");
            q = Q_VERB.matcher(q).replaceAll("");
            q = Q_LEAD_FILLER.matcher(q).replaceAll("");
            q = Q_KIND.matcher(q).replaceAll("");
            q = Q_TAIL.matcher(q).replaceAll("");
            q = q.replaceAll("^(?:by|from)\\s+", "");
            q = q.trim();
        } while (!q.equals(prev));
        // "X by Y" / "X from the album Y": the searcher matches the words in any order
        q = q.replaceAll("\\s+(?:by|from the album|from|off the album|off)\\s+", " ");
        return q.replaceAll("\\s+", " ").trim();
    }

    private static final Pattern REMIND_HEAD = Pattern.compile("^(remind me|reminder|set a reminder|set reminder|remember)( to| that| about)? (.+)$");

    /** "add a reminder ..." / "create a reminder ..." / "make me a reminder ...": the same as "reminder ...". */
    static final Pattern REMIND_ADD = Pattern.compile(
            "^(?:add|create|make|new|put in|schedule|set up|put|save)(?: me)?(?: (?:a|an|another|new|one more))? reminder\\b");

    /** "set a reminder" as the speech reader mishears it ("Senator reminder that Christmas is at 11.59 p.m."). */
    static final Pattern REMIND_MISHEARD = Pattern.compile(
            "^(?:senator|center|centre|cedar|seta|sent|send|said|sit|sat|sir|son|setter|set her|set our)(?: (?:a|an|the|me))? reminder\\b");

    private static Command matchRemind(String s, String raw, long now, TimeZone tz) {
        s = REMIND_MISHEARD.matcher(s).replaceFirst("reminder");
        s = REMIND_ADD.matcher(s).replaceFirst("reminder");
        Matcher m = REMIND_HEAD.matcher(s);
        if (!m.matches()) return null;
        String rest = m.group(3).trim();
        // "reminder for 5 pm to call the bank" -> "at 5 pm to call the bank"; "reminder for the dentist friday at 3" -> "the dentist ..."
        if (m.group(2) == null && rest.startsWith("for ")) rest = rest.matches("^for \\d.*") ? "at " + rest.substring(4) : rest.substring(4).trim();
        Command c = new Command(Type.REMIND, raw);

        // Form A: "remind me in 20 minutes to X" / "remind me at 5 pm to X" / "remind me tomorrow at 9 to X"
        Matcher lead = Pattern.compile("^((?:tomorrow |today )?(?:in|at|on|by) .+?|tomorrow|tonight) (?:to|that|about) (.+)$").matcher(rest);
        String firstWhen = null;
        if (lead.matches()) {
            long at = resolveWhen(lead.group(1), now, tz);
            if (at > 0) { c.at = at; c.label = stripLeadTo(lead.group(2)); return c; }
            firstWhen = lead.group(1);
        }
        // Form B: "remind me to X in 20 minutes" / "... at 5 pm" / "... tomorrow at 9".
        // Try every split point left to right; the first one whose tail reads as a time wins
        // ("check in on the oven at 5" -> skips "in on the oven at 5", takes "at 5").
        Matcher sp = Pattern.compile(" (?=(?:tomorrow|today|tonight|in|at|by|(?:on |this |next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))\\b)").matcher(rest);
        while (sp.find()) {
            String what = rest.substring(0, sp.start()).trim();
            String when = rest.substring(sp.end()).trim();
            if (what.isEmpty()) continue;
            long at = resolveWhen(when, now, tz);
            if (at > 0) { c.at = at; c.label = stripLeadTo(what); return c; }
            if (firstWhen == null) firstWhen = when;
        }
        c.label = stripLeadTo(rest);
        c.error = firstWhen != null
                ? "I could not read the time \"" + firstWhen + "\". Say: remind me to " + c.label + " at 5 pm, or in 20 minutes."
                : "I need a time. Say: remind me to " + c.label + " at 5 pm, or in 20 minutes.";
        return c;
    }

    private static String stripLeadTo(String x) {
        return x.replaceAll("^(to|that|about) ", "").replaceAll(" (is|starts)$", "").trim();
    }

    private static final Pattern TIMER = Pattern.compile(
            "^(?:set |start |make |give me |i need |i want )?(?:a |an |the |my )?(?:timer|countdown)(?: for| of)? (.+?)(?: timer)?$|^(.+?) timer$|^count down (?:from )?(.+)$");

    private static Command matchTimer(String s, String raw, long now) {
        Matcher m = TIMER.matcher(s);
        if (!m.matches()) return null;
        String d = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
        d = d.replaceAll("^(set |start |make |give me |i need |i want )+", "");
        Command c = new Command(Type.TIMER, raw);
        long ms = parseDuration(d);
        if (ms <= 0) {
            // "pause the timer", "the kitchen timer": not a request to set one; only a bare "set a timer" asks how long
            if (m.group(2) != null && !d.matches("^(?:a|an|the|my|new|another)?$")) return null;
            c.error = "How long? Say: set a timer for 10 minutes.";
            return c;
        }
        c.at = now + ms;
        c.label = describeDuration(ms);
        return c;
    }

    private static final Pattern ALARM = Pattern.compile(
            "^(?:(?:set|make|create|add|schedule|put|i need|i want|give me)(?: me)?(?: (?:an|a|my|the|another|new|one more))? alarm"
            + "|alarm|wake me(?: up)?|get me up)(?: for| at| to| on)? (.+)$");

    private static Command matchAlarm(String s, String raw, long now, TimeZone tz) {
        Matcher m = ALARM.matcher(s);
        if (!m.matches()) return null;
        String t = m.group(1).trim();
        Command c = new Command(Type.ALARM, raw);
        // "wake me at 6" means the morning unless am/pm or a 24h time says otherwise;
        // any alarm on a named later day ("6:30 tomorrow") reads 4-11 as the morning
        String hint = s.matches("^(wake|get me up).*") ? "am" : HINT_ALARM;
        long at = resolveWhen(t, now, tz, hint);
        if (at <= 0) { c.error = "I could not read the time \"" + t + "\". Say: set an alarm for 6:30 tomorrow morning."; return c; }
        c.at = at;
        Calendar k = Calendar.getInstance(tz, Locale.US);
        k.setTimeInMillis(at);
        c.label = formatClock(k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE));
        return c;
    }

    private static Command matchTime(String s, String raw) {
        if (s.matches("^(whats|what is|tell me|say)? ?(the )?(time|date|day)( is it| now| today| right now)?$")
                || s.matches("^what (time|day|date) is it( now| today)?$")
                || s.matches("^(whats|what is) (todays|the) date$"))
            return new Command(Type.TIME, raw);
        return null;
    }

    /* ======================= time & duration ======================= */

    /** softHint for alarms: on a named later day, an hour of 4-11 without am/pm is the morning. */
    static final String HINT_ALARM = "alarm";

    private static final String[] DOW = {"sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday"};
    private static final Pattern DAY_WORD = Pattern.compile(
            "\\b(?:(?:on|this|next|coming|this coming) )?(day after tomorrow|tomorrow|today|tonight|sunday|monday|tuesday|wednesday|thursday|friday|saturday)s?\\b");
    private static final Pattern PART_WORD = Pattern.compile(
            "\\b(?:(?:in the|this|tomorrow|at) )?(morning|afternoon|evening|night)\\b");

    /**
     * Resolves "in 20 minutes", "at 7:30 pm", "tomorrow at 9", "at half past 7", "tonight", "at noon",
     * "6:30 tomorrow morning", "tomorrow morning at 6:30", "noon tomorrow", "6:30 on monday". Returns epoch millis or -1.
     */
    static long resolveWhen(String when, long now, TimeZone tz) { return resolveWhen(when, now, tz, null); }

    /** softHint: "am"/"pm" used only when the phrase gives none and the hour is 1..12; HINT_ALARM see above. */
    static long resolveWhen(String when, long now, TimeZone tz, String softHint) {
        String w = when == null ? "" : when.trim();
        if (w.isEmpty()) return -1;
        // relative: "in 20 minutes" (but "in the morning" is a part of the day)
        if (w.startsWith("in ") && !w.matches("^in the (?:morning|afternoon|evening)\\b.*")) {
            long ms = parseDuration(w.substring(3));
            return ms > 0 ? now + ms : -1;
        }
        int dayOffset = -1;          // -1: no day said
        int weekday = -1;            // Calendar.SUNDAY.. when a weekday was said
        boolean nextWeek = false;
        String hint = null;          // am/pm from a part of the day
        String partDefault = null;   // default clock for a part of the day said alone
        Matcher d = DAY_WORD.matcher(w);
        if (d.find()) {
            String dw = d.group(1);
            nextWeek = d.group().startsWith("next ");
            if (dw.equals("tomorrow")) dayOffset = 1;
            else if (dw.equals("day after tomorrow")) dayOffset = 2;
            else if (dw.equals("today")) dayOffset = 0;
            else if (dw.equals("tonight")) { dayOffset = 0; hint = "pm"; partDefault = "8 pm"; }
            else for (int k = 0; k < DOW.length; k++) if (DOW[k].equals(dw)) weekday = k + 1;
            w = (w.substring(0, d.start()) + " " + w.substring(d.end())).trim();
            if (DAY_WORD.matcher(w).find()) return -1;   // two different days: refuse rather than guess
        }
        Matcher pm = PART_WORD.matcher(w);
        if (pm.find()) {
            String part = pm.group(1);
            hint = part.equals("morning") ? "am" : "pm";
            partDefault = part.equals("morning") ? "8 am" : part.equals("afternoon") ? "3 pm" : part.equals("evening") ? "6 pm" : "8 pm";
            w = (w.substring(0, pm.start()) + " " + w.substring(pm.end())).trim();
        }
        w = w.replaceAll("\\s+", " ").trim();
        w = w.replaceAll("^(?:at|by|on|for|around|about)\\s+", "").replaceAll("\\s+(?:at|on|by)$", "").trim();
        w = w.replaceAll("^(?:at|by|on|for|around|about)\\s+", "").trim();
        boolean daySaid = dayOffset >= 0 || weekday > 0;
        if (w.isEmpty()) {
            if (partDefault != null) w = partDefault;
            else if (dayOffset >= 1 || weekday > 0) w = "9 am";
            else return -1;
        }
        int[] hm = parseClock(w, hint);
        if (hm == null) return -1;
        if (hm[2] == 0 && softHint != null && !HINT_ALARM.equals(softHint)) {
            int[] h2 = parseClock(w, softHint);
            if (h2 != null) hm = h2;
        }
        if (hm[2] == 0 && HINT_ALARM.equals(softHint) && (dayOffset >= 1 || weekday > 0) && hm[0] >= 1 && hm[0] <= 12) {
            int h = hm[0];
            hm = new int[]{h >= 4 && h <= 11 ? h : h == 12 ? 12 : h + 12, hm[1], 1};
        }
        if (weekday > 0) {
            Calendar c = Calendar.getInstance(tz, Locale.US);
            c.setTimeInMillis(now);
            int ahead = (weekday - c.get(Calendar.DAY_OF_WEEK) + 7) % 7;
            if (nextWeek && ahead == 0) ahead = 7;
            long at = atDay(hm[0], hm[1], hm[2] == 1, ahead, now, tz);
            if (at <= now) at = atDay(hm[0], hm[1], hm[2] == 1, ahead + 7, now, tz);
            return at;
        }
        if (dayOffset >= 1) return atDay(hm[0], hm[1], hm[2] == 1, dayOffset, now, tz);
        if (!daySaid || dayOffset == 0) return nextOccurrence(hm[0], hm[1], hm[2] == 1, false, now, tz);
        return -1;
    }

    /** h:m on the day `days` after today. Unknown am/pm on a later day prefers the daytime reading (7..12 as is, 1..6 pm). */
    static long atDay(int h, int m, boolean ampmKnown, int days, long now, TimeZone tz) {
        if (days <= 0) {
            long best = Long.MAX_VALUE;
            List<Integer> hours = new ArrayList<>();
            hours.add(h);
            if (!ampmKnown && h >= 1 && h <= 12) hours.add(h == 12 ? 0 : h + 12);
            for (int hh : hours) {
                Calendar c = Calendar.getInstance(tz, Locale.US);
                c.setTimeInMillis(now);
                c.set(Calendar.SECOND, 0);
                c.set(Calendar.MILLISECOND, 0);
                c.set(Calendar.HOUR_OF_DAY, hh);
                c.set(Calendar.MINUTE, m);
                if (c.getTimeInMillis() > now) best = Math.min(best, c.getTimeInMillis());
            }
            return best == Long.MAX_VALUE ? -1 : best;
        }
        int hh = ampmKnown || h < 1 || h > 12 ? h : (h == 12 ? 12 : h >= 7 ? h : h + 12);
        Calendar c = Calendar.getInstance(tz, Locale.US);
        c.setTimeInMillis(now);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_YEAR, days);
        c.set(Calendar.HOUR_OF_DAY, hh);
        c.set(Calendar.MINUTE, m);
        return c.getTimeInMillis();
    }

    /**
     * Returns {hour24, minute, ampmKnown(0/1)} or null. Accepts "7", "7:30", "7 30", "7.30", "0730", "19:05",
     * "7 am", "12 pm", "noon", "midnight", "half past 7", "quarter to 8", "10 past 6", "7 oclock",
     * "7 in the morning", "8 at night".
     */
    static int[] parseClock(String in, String hint) {
        String s = in.trim();
        String ap = hint;
        boolean apSaid = false;   // am/pm spoken in the phrase (a soft hint describes the result, not the "to N" hour)
        Matcher apm = Pattern.compile("^(.*?) ?\\b(am|pm|in the morning|this morning|in the afternoon|this afternoon|in the evening|this evening|at night|tonight)$").matcher(s);
        if (apm.matches()) {
            String q = apm.group(2);
            ap = (q.equals("am") || q.contains("morning")) ? "am" : "pm";
            apSaid = true;
            s = apm.group(1).trim();
        }
        s = s.replace(" oclock", "").replace("oclock", "").trim();
        if (s.equals("noon") || s.equals("midday")) return new int[]{12, 0, 1};
        if (s.equals("midnight")) return new int[]{0, 0, 1};

        int h = -1, mi = 0;
        Matcher m;
        if ((m = Pattern.compile("^half past (\\d{1,2})$").matcher(s)).matches()) { h = i(m.group(1)); mi = 30; }
        else if ((m = Pattern.compile("^(?:a )?quarter past (\\d{1,2})$").matcher(s)).matches()) { h = i(m.group(1)); mi = 15; }
        else if ((m = Pattern.compile("^(?:a )?quarter (?:to|til|till|of) (\\d{1,2})$").matcher(s)).matches()) { mi = 45; h = hourBefore(i(m.group(1))); ap = apSaid ? meridiemBefore(i(m.group(1)), ap) : ap; }
        else if ((m = Pattern.compile("^(\\d{1,2})(?: minutes?)? past (\\d{1,2})$").matcher(s)).matches()) { mi = i(m.group(1)); h = i(m.group(2)); }
        else if ((m = Pattern.compile("^(\\d{1,2})(?: minutes?)? (?:to|til|till|of) (\\d{1,2})$").matcher(s)).matches()) { mi = 60 - i(m.group(1)); h = hourBefore(i(m.group(2))); ap = apSaid ? meridiemBefore(i(m.group(2)), ap) : ap; }
        else if ((m = Pattern.compile("^(\\d{1,2})[: .](\\d{2})$").matcher(s)).matches()) { h = i(m.group(1)); mi = i(m.group(2)); }
        else if ((m = Pattern.compile("^(\\d{1,2})$").matcher(s)).matches()) { h = i(m.group(1)); }
        else if ((m = Pattern.compile("^(\\d{3,4})$").matcher(s)).matches()) { int v = i(m.group(1)); h = v / 100; mi = v % 100; }
        else return null;

        if (mi < 0 || mi > 59 || h < 0 || h > 23) return null;
        if (ap != null) {
            if (h < 1 || h > 12) return h > 12 && ap.equals("pm") ? new int[]{h, mi, 1} : null;
            if (ap.equals("am")) h = (h == 12) ? 0 : h;
            else h = (h == 12) ? 12 : h + 12;
            return new int[]{h, mi, 1};
        }
        // 13-23 or a leading zero ("07:30") is unambiguous 24h
        boolean known = h == 0 || h > 12 || in.trim().matches("^0\\d.*");
        return new int[]{h, mi, known ? 1 : 0};
    }

    /**
     * Next future moment at h:m. If am/pm is unknown and h is 1..12, picks whichever of h and h+12
     * comes first (so "7:30" at 10 pm means 7:30 am tomorrow; at 3 pm it means 7:30 pm today).
     */
    static long nextOccurrence(int h, int m, boolean ampmKnown, boolean tomorrow, long now, TimeZone tz) {
        List<Integer> hours = new ArrayList<>();
        if (tomorrow && !ampmKnown && h >= 1 && h <= 12) {
            // "tomorrow at 12" / "tomorrow at 3": prefer the daytime reading (7..12 = morning/noon, 1..6 = afternoon)
            hours.add(h == 12 ? 12 : h >= 7 ? h : h + 12);
        } else {
            hours.add(h);
            if (!ampmKnown && h >= 1 && h <= 12) hours.add(h == 12 ? 0 : h + 12);
        }
        long best = Long.MAX_VALUE;
        for (int hh : hours) {
            Calendar c = Calendar.getInstance(tz, Locale.US);
            c.setTimeInMillis(now);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            if (tomorrow) c.add(Calendar.DAY_OF_YEAR, 1);
            c.set(Calendar.HOUR_OF_DAY, hh);
            c.set(Calendar.MINUTE, m);
            if (!tomorrow) while (c.getTimeInMillis() <= now) c.add(Calendar.DAY_OF_YEAR, 1);
            best = Math.min(best, c.getTimeInMillis());
        }
        return best;
    }

    private static final String UNIT = "(hours?|hrs?|minutes?|mins?|seconds?|secs?)";

    /**
     * "10 minutes", "1 hour and 30 minutes", "90 seconds", "an hour", "half an hour", "1.5 hours", "2h 5m",
     * "a minute and a half", "one and a half minutes", "2 hours and a half".
     */
    static long parseDuration(String in) {
        String s = " " + in.trim().replace(",", " ").replaceAll("\\s+", " ") + " ";
        s = s.replaceAll(" an? (hour|minute|second|min|sec)s? and an? half ", " 1.5 $1s ");
        s = s.replaceAll(" (\\d+) and an? half " + UNIT + " ", " $1.5 $2 ");
        s = s.replaceAll(" (\\d+) " + UNIT + " and an? half ", " $1.5 $2 ");
        s = s.replaceAll(" (\\d+(?:\\.\\d+)?) " + UNIT + " and an? half ", " $1 $2 ");   // already decimal: ignore the half
        s = s.replace(" and ", " ");
        s = s.replaceAll(" (an?|one|1) half (an? )?hours? ", " 30 minutes ");
        s = s.replaceAll(" half an? hour ", " 30 minutes ");
        s = s.replaceAll(" half an? minute ", " 30 seconds ");
        s = s.replaceAll(" an? (hour|minute|second|min|sec)", " 1 $1");
        s = s.replaceAll(" a couple (of )?", " 2 ").replaceAll(" a few ", " 3 ");
        s = s.replaceAll("(\\d)(h|hr|hrs|m|min|mins|s|sec|secs)\\b", "$1 $2");
        Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?) ?(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\\b").matcher(s);
        double total = 0;
        boolean any = false;
        while (m.find()) {
            double v = Double.parseDouble(m.group(1));
            String u = m.group(2);
            if (u.startsWith("h")) total += v * 3600_000d;
            else if (u.startsWith("m")) total += v * 60_000d;
            else total += v * 1000d;
            any = true;
        }
        if (!any) {
            // bare number = minutes ("timer for 5")
            Matcher b = Pattern.compile("^ (\\d+(?:\\.\\d+)?) $").matcher(s);
            if (b.matches()) {
                long ms = Math.round(Double.parseDouble(b.group(1)) * 60_000d);
                return ms > 0 && ms <= 7L * 24 * 3600_000L ? ms : -1;
            }
            return -1;
        }
        long ms = Math.round(total);
        if (ms <= 0 || ms > 7L * 24 * 3600_000L) return -1;
        return ms;
    }

    static String describeDuration(long ms) {
        long sec = Math.round(ms / 1000.0);
        long h = sec / 3600, mi = (sec % 3600) / 60, se = sec % 60;
        StringBuilder b = new StringBuilder();
        if (h > 0) b.append(h).append(h == 1 ? " hour" : " hours");
        if (mi > 0) b.append(b.length() > 0 ? " " : "").append(mi).append(mi == 1 ? " minute" : " minutes");
        if (se > 0) b.append(b.length() > 0 ? " " : "").append(se).append(se == 1 ? " second" : " seconds");
        return b.length() == 0 ? "0 seconds" : b.toString();
    }

    static String formatClock(int h24, int m) {
        int h = h24 % 12 == 0 ? 12 : h24 % 12;
        return String.format(Locale.US, "%d:%02d %s", h, m, h24 < 12 ? "AM" : "PM");
    }

    private static int i(String x) { return Integer.parseInt(x); }

    /** "to/of N": the hour before N on the 12-hour clock (1 -> 12); 24h input ("to 13") stays 24h; 0 -> 23. */
    private static int hourBefore(int n) {
        if (n == 0) return 23;
        if (n == 1) return 12;
        return n - 1;
    }

    /** "quarter to 12 pm" is 11:45 AM: crossing 12 flips the meridiem. */
    private static String meridiemBefore(int n, String ap) {
        if (ap == null || n != 12) return ap;
        return ap.equals("am") ? "pm" : "am";
    }

    /* ======================= edit distance ======================= */

    static int lev(String a, String b) {
        int[] p = new int[b.length() + 1], c = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) p[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            c[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                c[j] = Math.min(Math.min(c[j - 1] + 1, p[j] + 1), p[j - 1] + cost);
            }
            int[] t = p; p = c; c = t;
        }
        return p[b.length()];
    }
}
