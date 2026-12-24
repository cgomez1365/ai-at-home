package com.brokengear.aiathome;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "If you hear X, do Y": the phrase database in front of the small model, and the part that grows.
 * The model's weights never change; new phrasings come from being taught ("when I say X, Y") and from {@link #study},
 * which reads the chat log for a sentence that was missed and then repeated as a command that worked.
 * Only harmless, undoable things can be learned: sound, music, the screen, the time. Never reminders, alarms,
 * lists or anything that cannot be undone.
 */
public final class Phrasebook {
    /** { the command it runs, other ways of saying it... }. The router's own wording needs no entry. */
    static final String[][] SEED = {
        {"volume up", "voluna", "the volume up", "volume app", "speak up", "talk louder", "i cant hear you",
            "i can barely hear it", "i can barely hear you", "its too quiet", "thats too quiet", "way louder",
            "even louder", "much louder", "more sound", "more volume please", "pump up the volume",
            "pump up the music", "turn the volume up more", "turn it up loud", "turn it way up", "crank it up",
            "crank up the volume", "boost the volume", "give it some volume"},
        {"volume down", "the volume down", "volume town", "not so loud", "not that loud", "thats loud", "its loud",
            "way too loud", "less sound", "less loud", "bring the volume down", "turn it down low",
            "turn it way down", "turn it down a lot", "quiet it down", "keep it down", "lower it", "lower it a bit",
            "lower the music", "softer please", "ease up on the volume", "my ears"},
        {"mute", "mews", "shut up", "hush", "shush", "silence", "zip it", "no sound", "no more sound",
            "sound off please", "turn off the sound", "turn the volume off", "volume off", "kill the sound",
            "kill the volume", "turn the music off for now", "shut the music up"},
        {"unmute", "unm", "i want sound", "turn the sound on", "bring the sound back", "give me sound",
            "sound again", "you can talk again", "turn the volume back on",
            "volume back on"},
        {"rewind", "back it up", "go back a little bit", "go back a bit more", "rewind that part",
            "rewind a few seconds", "what did they say", "what did he say", "what did she say", "i missed that",
            "i missed that part", "back up a bit", "jump back a bit"},
        {"fast forward", "skip a bit", "move ahead", "move it forward", "jump forward a bit", "go forward a little",
            "skip this part", "get past this part"},
        {"start over", "run it back", "take it from the top",
            "from the beginning", "from the start", "replay that", "one more time", "start the song again",
            "do that song again"},
        {"brightness up", "broadness up", "brightness are", "i cant see the screen",
            "i cant see it", "lights up", "turn up the light", "turn up the screen", "more brightness", "more light",
            "its too dim", "the screen is too dim", "brighten up", "brighten the screen", "light it up"},
        {"brightness down", "broadness down", "thats bright", "way too bright", "the screen is so bright",
            "turn down the light", "turn down the screen", "lower the light", "less light", "less brightness",
            "dim it", "dim it down", "dim the light", "that hurts my eyes", "it hurts my eyes", "night light"},
        {"pause the music", "pause it for a second", "pause for a second", "hold the music", "pause that for me",
            "freeze the song", "stop for a second", "one second pause"},
        {"resume the music", "keep playing", "carry on the music", "turn the music back on", "bring the music back",
            "unpause", "un pause", "you can play now", "go ahead and play"},
        {"skip the song", "i dont like this one", "i dont like this song", "not this one", "not this song",
            "change the song", "change it", "another song", "another one", "different song", "play something else",
            "i hate this song", "next please", "move to the next one"},
        {"previous song", "the one before", "go to the last one", "the last one again", "go back a song",
            "back one song", "what was that last song play it"},
        {"shuffle", "surprise me", "play anything", "play us something", "play me something",
            "put on some tunes", "lets have some music", "music please", "dj it up"},
        {"whats playing", "whats the name of this", "who is this by", "whos this", "who made this song",
            "what band is this", "what artist is this", "name this song", "tell me this song"},
        {"what time is it", "do you have the time", "got the time", "what time you got", "how late is it",
            "whats the hour", "time check"},
        {"how long is left", "how much longer", "how long do i have left on it", "is the timer almost done",
            "hows the timer doing"},
        {"what alarms do i have", "did i set an alarm", "is there an alarm set", "am i getting woken up"},
    };

    /** SEED as the router sees it ("this one" arrives as "this 1"). */
    private static final String[][] HEARD = normalized(SEED);

    private static String[][] normalized(String[][] seed) {
        String[][] out = new String[seed.length][];
        for (int r = 0; r < seed.length; r++) {
            out[r] = new String[seed[r].length];
            out[r][0] = seed[r][0];
            for (int i = 1; i < seed[r].length; i++) out[r][i] = CommandRouter.normalize(seed[r][i]);
        }
        return out;
    }

    static final int SIGHTINGS = 3;          // a phrase that sounds nothing like the command needs this many
    static final double ALIKE = 0.6;         // one that sounds like it (a mishearing) is learned at once
    static final long CORRECTION_MS = 30_000L;
    private static final int MAX_LEARNED = 500;

    static final class Learned {
        final String command;
        String source;       // "taught" | "noticed"
        int seen;
        Learned(String command, String source, int seen) { this.command = command; this.source = source; this.seen = seen; }
        boolean active() { return "taught".equals(source) || seen >= SIGHTINGS; }
    }

    /** One line of the chat log. */
    static final class Turn {
        final long ts;
        final String role, text, brain;
        Turn(long ts, String role, String text, String brain) { this.ts = ts; this.role = role; this.text = text; this.brain = brain; }
    }

    private final Map<String, Learned> learned = new LinkedHashMap<>();
    private final List<String> missed = new ArrayList<>();
    private final File file;
    private long studiedTo;

    Phrasebook(File file) {
        this.file = file;
        load();
    }

    /* ---------- using it ---------- */

    /** The command for a normalized sentence the router did not know, or null. */
    synchronized String lookup(String n) {
        if (n == null || n.isEmpty()) return null;
        Learned l = learned.get(n);
        if (l != null && l.active()) return l.command;
        // "volume down volume down": said or heard twice is still once
        int mid = n.length() / 2;
        if (n.length() % 2 == 1 && n.charAt(mid) == ' ' && n.substring(0, mid).equals(n.substring(mid + 1))) return safeCommand(n.substring(0, mid));
        String near = null;
        for (String[] row : HEARD) {
            for (int i = 1; i < row.length; i++) {
                if (row[i].equals(n)) return row[0];
                // one wrong letter in a longer phrase ("volume towm"); never when two commands are that close
                if (n.length() >= 9 && oneTypo(n, row[i])) {
                    if (near != null && !near.equals(row[0])) return null;
                    near = row[0];
                }
            }
        }
        return near;
    }

    /** The sentence as a command that is safe to learn (router wording or a seed), or null. */
    String safeCommand(String n) {
        if (n == null || n.isEmpty()) return null;
        CommandRouter.Command c = CommandRouter.parse(n, 0L, TimeZone.getDefault());
        if (c.type == CommandRouter.Type.UNKNOWN) return lookup(n);
        switch (c.type) {
            case PLAY: case MUSIC_SHUFFLE: case MUSIC_PAUSE: case MUSIC_RESUME: case MUSIC_STOP: case MUSIC_NEXT:
            case MUSIC_PREV: case MUSIC_RESTART: case MUSIC_SEEK: case MUSIC_VOLUME: case SOUND_MUTE: case BRIGHTNESS:
            case NOW_PLAYING: case TIME: case TIMER_QUERY: case ALARM_QUERY:
                return n;
            default:
                return null;
        }
    }

    /**
     * The two speech readers disagree. The second one wins unless what it wrote means nothing while the first one's
     * is a sound, music or screen command ("volume up" was rewritten as "Voluna").
     */
    static String better(String chosen, String first) {
        String a = WakePhrase.stripLeading(chosen == null ? "" : chosen.trim(), "hey indigo");
        String b = WakePhrase.stripLeading(first == null ? "" : first.trim(), "hey indigo");
        String na = CommandRouter.normalize(a), nb = CommandRouter.normalize(b);
        if (na.equals(nb) || nb.isEmpty() || na.split(" ").length > nb.split(" ").length + 2) return chosen;
        Phrasebook seeds = new Phrasebook(null);
        TimeZone tz = TimeZone.getDefault();
        boolean meansSomething = !na.isEmpty() && (seeds.lookup(na) != null || CommandRouter.parse(a, 0L, tz).type != CommandRouter.Type.UNKNOWN);
        if (meansSomething) return chosen;
        String known = seeds.lookup(nb);
        CommandRouter.Command c = CommandRouter.parse(known != null ? known : b, 0L, tz);
        switch (c.type) {
            case MUSIC_PAUSE: case MUSIC_STOP: case MUSIC_NEXT: case MUSIC_PREV: case MUSIC_RESTART: case MUSIC_SEEK:
            case MUSIC_VOLUME: case SOUND_MUTE: case BRIGHTNESS:
                return first;
            default:
                return chosen;
        }
    }

    /* ---------- being taught ---------- */

    private static final Pattern LESSON = Pattern.compile("^(?:when|if|whenever) (?:i say|you hear|i tell you) (.+)$");
    private static final Pattern FORGET = Pattern.compile("^(?:unlearn|forget the phrase|forget when i say) (.+)$");
    private static final Pattern FORGET_ALL = Pattern.compile("^(?:forget|unlearn) (?:everything|all) (?:that )?(?:i taught you|you(?: have|ve)? learned)$|^forget what i taught you$");
    private static final Pattern RECAP = Pattern.compile("^(?:what (?:have you|did you) learn(?:ed)?(?: (?:so far|today|lately))?|what did you miss)$");

    /** The reply to a sentence about learning, or null when the sentence is something else. */
    synchronized String talk(String n) {
        if (n == null) return null;
        if (RECAP.matcher(n).matches()) return recap();
        if (FORGET_ALL.matcher(n).matches()) {
            int count = learned.size();
            learned.clear();
            save();
            return count == 0 ? "I had not learned anything yet." : "Done. I forgot " + count + (count == 1 ? " phrase." : " phrases.");
        }
        Matcher f = FORGET.matcher(n);
        if (f.matches()) {
            String heard = f.group(1).trim();
            if (learned.remove(heard) == null) return "I never learned \u201c" + heard + "\u201d.";
            save();
            return "Okay, I forgot \u201c" + heard + "\u201d.";
        }
        Matcher m = LESSON.matcher(n);
        if (!m.matches()) return null;
        String[] words = m.group(1).split(" ");
        for (int cut = 1; cut < words.length; cut++) {
            String heard = join(words, 0, cut);
            String rest = join(words, cut, words.length)
                    .replaceAll("^(?:then |do |just |you |should |it means |that means |means )+", "");
            String command = safeCommand(CommandRouter.normalize(rest));
            if (command == null) continue;
            if (heard.length() < 4 || WakePhrase.isStray(heard) || heard.matches("yes|no|yeah|okay|sure|cancel|undo|confirm"))
                return "\u201c" + heard + "\u201d is too short or too common to use.";
            if (safeCommand(heard) != null && lookup(heard) == null) return "\u201c" + heard + "\u201d already means something.";
            put(heard, new Learned(command, "taught", SIGHTINGS));
            save();
            return "Got it. When you say \u201c" + heard + "\u201d, I'll do \u201c" + command + "\u201d.";
        }
        return "I can learn sound, music and screen commands. Say: when I say party time, volume up.";
    }

    private String recap() {
        StringBuilder b = new StringBuilder();
        int shown = 0, total = 0;
        for (Map.Entry<String, Learned> e : learned.entrySet()) if (e.getValue().active()) total++;
        for (Map.Entry<String, Learned> e : learned.entrySet()) {
            if (!e.getValue().active() || ++shown <= total - 5) continue;
            b.append("\n\u201c").append(e.getKey()).append("\u201d \u2192 ").append(e.getValue().command);
        }
        String out = total == 0 ? "I haven't learned a new phrase yet." : "I've learned " + total + (total == 1 ? " phrase:" : " phrases:") + b;
        if (!missed.isEmpty()) {
            out += "\nI didn't catch:";
            for (int i = Math.max(0, missed.size() - 3); i < missed.size(); i++) out += "\n\u201c" + missed.get(i) + "\u201d";
        }
        return out;
    }

    /* ---------- learning from the log, while idle ---------- */

    private static final Pattern NOT_A_COMMAND = Pattern.compile(
            "(?s)^(?:what|why|how|who|when|where|which|is|are|am|do|does|did|can i|tell|explain)\\b.*|.*\\b(remind|reminder|remember|add|list|calendar|alarm|timer|restart|reboot|delete|remove|cancel)\\b.*");

    /**
     * Looks for "missed, then said again as a command that works". Turns must be oldest first; anything already
     * studied is skipped. @return the number of phrases that became usable
     */
    synchronized int study(List<Turn> turns) {
        int gained = 0;
        String heard = null;          // the last sentence the model had to answer
        long heardAt = 0;
        String asked = null;
        long askedAt = 0, newest = studiedTo;
        for (Turn t : turns) {
            if ("user".equals(t.role)) {
                String n = CommandRouter.normalize(t.text);
                String command = safeCommand(n);
                if (command != null && heard != null && t.ts > studiedTo && t.ts - heardAt <= CORRECTION_MS && notice(heard, command)) gained++;
                if (command != null) heard = null;
                asked = n;
                askedAt = t.ts;
            } else if (asked != null) {
                boolean model = t.brain != null && !t.brain.isEmpty() && !"instant".equals(t.brain);
                if (model && worthLearning(asked)) {
                    heard = asked;
                    heardAt = t.ts;
                    if (askedAt > studiedTo && !missed.contains(asked)) missed.add(asked);
                }
                asked = null;
            }
            newest = Math.max(newest, t.ts);
        }
        while (missed.size() > 20) missed.remove(0);
        if (newest != studiedTo) {
            studiedTo = newest;
            save();
        }
        return gained;
    }

    private boolean worthLearning(String n) {
        int words = n.split(" ").length;
        return words >= 1 && words <= 5 && n.length() >= 4 && !WakePhrase.isStray(n)
                && !NOT_A_COMMAND.matcher(n).matches() && safeCommand(n) == null;
    }

    private boolean notice(String heard, String command) {
        Learned l = learned.get(heard);
        if (l != null && l.active()) return false;
        if (l != null && !l.command.equals(command)) { learned.remove(heard); return false; }   // two meanings: neither
        if (l == null) l = new Learned(command, "noticed", 0);
        l.seen++;
        if (alike(heard, command)) l.seen = SIGHTINGS;
        put(heard, l);
        if (l.active()) missed.remove(heard);
        return l.active();
    }

    /** Does the missed sentence sound like the command, or like one of its other wordings? */
    private static boolean alike(String heard, String command) {
        if (similarity(heard, command) >= ALIKE) return true;
        for (String[] row : HEARD) {
            if (!row[0].equals(command)) continue;
            for (int i = 1; i < row.length; i++) if (similarity(heard, row[i]) >= ALIKE) return true;
        }
        return false;
    }

    /** Same words, except one word of four or more letters that is one letter off. */
    static boolean oneTypo(String a, String b) {
        String[] x = a.split(" "), y = b.split(" ");
        if (x.length != y.length) return false;
        int off = 0;
        for (int i = 0; i < x.length; i++) {
            if (x[i].equals(y[i])) continue;
            if (++off > 1 || x[i].length() < 4 || y[i].length() < 4 || distance(x[i], y[i], 1) > 1) return false;
        }
        return off == 1;
    }

    static double similarity(String a, String b) {
        int longest = Math.max(a.length(), b.length());
        return longest == 0 ? 1 : 1.0 - (double) distance(a, b, longest) / longest;
    }

    /** Edit distance, giving up (limit + 1) once it must exceed the limit. */
    static int distance(String a, String b, int limit) {
        if (Math.abs(a.length() - b.length()) > limit) return limit + 1;
        int[] row = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int diag = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int up = row[j];
                row[j] = a.charAt(i - 1) == b.charAt(j - 1) ? diag : 1 + Math.min(diag, Math.min(up, row[j - 1]));
                diag = up;
            }
        }
        return row[b.length()];
    }

    private static String join(String[] w, int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < to; i++) b.append(i == from ? "" : " ").append(w[i]);
        return b.toString();
    }

    private void put(String heard, Learned l) {
        learned.remove(heard);
        learned.put(heard, l);
        while (learned.size() > MAX_LEARNED) learned.remove(learned.keySet().iterator().next());
    }

    /* ---------- the file: one tab-separated line per phrase ---------- */

    private void load() {
        if (file == null || !file.isFile()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t");
                try {
                    if (f.length == 2 && f[0].equals("studied")) studiedTo = Long.parseLong(f[1]);
                    else if (f.length == 2 && f[0].equals("missed")) missed.add(f[1]);
                    else if (f.length == 4) learned.put(f[0], new Learned(f[1], f[2], Integer.parseInt(f[3])));
                } catch (NumberFormatException ignored) {}
            }
        } catch (java.io.IOException ignored) {}
    }

    private void save() {
        if (file == null) return;
        File tmp = new File(file.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write("studied\t" + studiedTo + "\n");
            for (String m : missed) w.write("missed\t" + m + "\n");
            for (Map.Entry<String, Learned> e : learned.entrySet())
                w.write(e.getKey() + "\t" + e.getValue().command + "\t" + e.getValue().source + "\t" + e.getValue().seen + "\n");
        } catch (java.io.IOException e) {
            return;
        }
        if (!tmp.renameTo(file)) tmp.delete();
    }
}
