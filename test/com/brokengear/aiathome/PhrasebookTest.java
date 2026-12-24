package com.brokengear.aiathome;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

public final class PhrasebookTest {
    static int passed, failed;
    static void check(String name, boolean ok, String info) { if (ok) passed++; else { failed++; System.out.println("FAIL " + name + " " + info); } }

    static CommandRouter.Command cmd(String said) { return CommandRouter.parse(said, 1798135200000L, TimeZone.getTimeZone("America/Los_Angeles")); }

    static Phrasebook.Turn u(long ts, String text) { return new Phrasebook.Turn(ts, "user", text, null); }
    static Phrasebook.Turn a(long ts, String brain) { return new Phrasebook.Turn(ts, "assistant", "x", brain); }

    public static void main(String[] args) throws Exception {
        String[][] expect = {
            {"volume up", "MUSIC_VOLUME", "up"}, {"volume down", "MUSIC_VOLUME", "down"}, {"mute", "SOUND_MUTE", "on"},
            {"unmute", "SOUND_MUTE", "off"}, {"rewind", "MUSIC_SEEK", "-15"}, {"rewind 30 seconds", "MUSIC_SEEK", "-30"},
            {"go back ten seconds", "MUSIC_SEEK", "-10"}, {"fast forward", "MUSIC_SEEK", "15"}, {"start over", "MUSIC_RESTART", null},
            {"brightness up", "BRIGHTNESS", "up"}, {"brightness down", "BRIGHTNESS", "down"}, {"set brightness to 60", "BRIGHTNESS", "60"},
            {"start that over", "MUSIC_RESTART", null}, {"play that back", "MUSIC_RESTART", null}, {"play that one again", "MUSIC_RESTART", null},
            {"make the screen brighter", "BRIGHTNESS", "up"}, {"skip ahead", "MUSIC_NEXT", null}, {"previous song", "MUSIC_PREV", null},
        };
        for (String[] e : expect) {
            CommandRouter.Command c = cmd(e[0]);
            check("router " + e[0], c.type.name().equals(e[1]) && (e[2] == null || e[2].equals(c.label)), c.type + " " + c.label);
        }

        Phrasebook seeds = new Phrasebook(null);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] row : Phrasebook.SEED) {
            check("seed runs " + row[0], seeds.safeCommand(row[0]) != null, row[0]);
            for (int i = 1; i < row.length; i++) {
                String n = CommandRouter.normalize(row[i]);
                CommandRouter.Command own = cmd(row[i]), want = cmd(row[0]);
                boolean agrees = own.type == want.type && (want.label == null || want.label.equals(own.label));
                check("seed found " + row[i], own.type == CommandRouter.Type.UNKNOWN ? row[0].equals(seeds.lookup(n)) : agrees,
                        "router=" + own.type + " " + own.label + " book=" + seeds.lookup(n));
                check("seed once " + row[i], seen.add(n), "listed twice");
            }
        }
        check("one wrong letter", "volume down".equals(seeds.lookup("volume towm")), "");
        check("unknown stays unknown", seeds.lookup("did you hear that") == null && seeds.lookup("i cant sleep") == null, "");
        for (String no : new String[]{"i can hear you", "i can see it", "i can see the screen", "i do like this song", "i like this one",
                "not that song", "that was loud", "we need milk", "put something in the oven", "change the sheets", "he is so bright",
                "one more thing", "go back to sleep", "keep it", "did you hear that", "this is the"})
            check("leave alone: " + no, seeds.lookup(CommandRouter.normalize(no)) == null && cmd(no).type == CommandRouter.Type.UNKNOWN,
                    seeds.lookup(CommandRouter.normalize(no)) + " / " + cmd(no).type);
        check("never a reminder", seeds.safeCommand(CommandRouter.normalize("remind me to call at 5 pm")) == null, "");

        // what a real phone wrote for spoken test clips
        check("voluna", "volume up".equals(Phrasebook.better("Volumina", "volume up")), "");
        check("broadness", "brightness up".equals(Phrasebook.better("Bright mess up.", "brightness up")), "");
        check("good second reading kept", "Unmute.".equals(Phrasebook.better("Unmute.", "the muse")), "");
        check("long sentence kept", "can you tell me about the moon".equals(Phrasebook.better("can you tell me about the moon", "mute")), "");
        check("said twice", "volume down".equals(seeds.lookup("volume down volume down")), "");
        check("seed voluna", "volume up".equals(seeds.lookup("voluna")) && "mute".equals(seeds.lookup("mews")), "");

        File f = File.createTempFile("book", ".tsv");
        f.delete();
        Phrasebook book = new Phrasebook(f);
        String said = book.talk(CommandRouter.normalize("When I say party time, turn it up."));
        check("taught", said != null && said.startsWith("Got it") && "turn it up".equals(book.lookup("party time")), said);
        check("survives restart", "turn it up".equals(new Phrasebook(f).lookup("party time")), "");
        check("no teaching reminders", book.talk("when i say bananas remind me to buy milk").startsWith("I can learn") && book.lookup("bananas") == null, "");
        check("cannot redefine", book.talk("when i say pause volume up").contains("already means"), "");
        check("recap", book.talk("what have you learned").contains("party time"), "");
        check("forget", book.talk("unlearn party time").startsWith("Okay") && book.lookup("party time") == null, "");
        check("other talk ignored", book.talk("what is the weather") == null, "");

        // a mishearing, then the right words: learned at once
        List<Phrasebook.Turn> log = new ArrayList<>();
        log.add(u(1000, "volume upper")); log.add(a(2000, "Mini 1.5B")); log.add(u(9000, "volume up")); log.add(a(9100, "instant"));
        check("noticed", book.study(log) == 1 && "volume up".equals(book.lookup("volume upper")), "" + book.lookup("volume upper"));
        check("not twice", book.study(log) == 0, "");
        // something that sounds nothing like it needs three sightings
        for (int k = 1; k <= 3; k++) {
            List<Phrasebook.Turn> more = new ArrayList<>();
            long t = 100_000L * k;
            more.add(u(t, "zebra crossing")); more.add(a(t + 1000, "Phone 0.5B")); more.add(u(t + 5000, "pause"));
            book.study(more);
            check("sighting " + k, (book.lookup("zebra crossing") != null) == (k == 3), "" + book.lookup("zebra crossing"));
        }
        // chatter, questions, slow replies and reminders teach nothing
        List<Phrasebook.Turn> junk = new ArrayList<>();
        junk.add(u(900_000, "what time is dinner")); junk.add(a(901_000, "Mini 1.5B")); junk.add(u(903_000, "pause"));
        junk.add(u(910_000, "set a reminder pls")); junk.add(a(911_000, "Mini 1.5B")); junk.add(u(913_000, "pause"));
        junk.add(u(920_000, "pausse")); junk.add(a(921_000, "Mini 1.5B")); junk.add(u(990_000, "pause"));
        check("junk", book.study(junk) == 0 && book.lookup("what time is dinner") == null && book.lookup("set a reminder pls") == null, "");
        f.delete();

        // the model may talk, but not claim it acted
        check("fake done", Guard.honest("set a reminder for christmas", "Reminder set for tonight.").startsWith("I couldn"), "");
        check("plain talk kept", "Today is Christmas.".equals(Guard.honest("what day is it", "Today is Christmas.")), "");
        check("misheard reminder", cmd("Senator reminder that Christmas is at 11.59 p.m. today.").type == CommandRouter.Type.REMIND, "");

        File m = File.createTempFile("demo", ".tsv");
        m.delete();
        AtHome demo = new AtHome(m);
        check("demo code", demo.hear("volume up").startsWith("code: music volume"), "");
        check("demo book", demo.hear("speak up").startsWith("phrase book:"), "");
        check("demo model", demo.hear("volume upper").startsWith("model:"), "");
        check("demo learns", demo.hear("volume up").contains("learned a new phrase") && demo.hear("volume upper").startsWith("phrase book:"), "");
        m.delete();

        System.out.println("PhrasebookTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
