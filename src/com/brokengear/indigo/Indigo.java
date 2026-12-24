package com.brokengear.indigo;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Type what you would say. See what the code does with it, and when a model would be asked at all. */
public final class Indigo {
    private final Phrasebook book;
    private final List<Phrasebook.Turn> turns = new ArrayList<>();
    private String lastAsked = "";
    private long clock;

    Indigo(File memory) {
        book = new Phrasebook(memory);
    }

    String hear(String said) {
        if (said.toLowerCase(Locale.US).startsWith("model:")) {
            return "shown to the user: " + Guard.honest(lastAsked, said.substring(6).trim());
        }
        lastAsked = said;
        String n = CommandRouter.normalize(said);
        String lesson = book.talk(n);
        if (lesson != null) return lesson;

        long now = System.currentTimeMillis();
        CommandRouter.Command c = CommandRouter.parse(said, now, TimeZone.getDefault());
        String how = "code";
        if (c.type == CommandRouter.Type.UNKNOWN) {
            String known = book.lookup(n);
            if (known != null) {
                c = CommandRouter.parse(known, now, TimeZone.getDefault());
                how = "phrase book";
            }
        }
        boolean model = c.type == CommandRouter.Type.UNKNOWN;
        String out = model
                ? "model: code does not know this one, so your model would answer it."
                        + "\n  try typing   model: Sure, done!   to see the guard"
                : how + ": " + describe(c);

        clock = Math.max(now, clock + 1);
        turns.add(new Phrasebook.Turn(clock, "user", said, null));
        turns.add(new Phrasebook.Turn(++clock, "assistant", out, model ? "model" : "instant"));
        if (book.study(turns) > 0) out += "\n(learned a new phrase. Type: what have you learned)";
        return out;
    }

    private static String describe(CommandRouter.Command c) {
        String s = c.type.name().toLowerCase(Locale.US).replace('_', ' ');
        if (c.label != null) s += " \"" + c.label + "\"";
        if (c.at > 0) s += " at " + new SimpleDateFormat("EEE h:mm a", Locale.US).format(new Date(c.at));
        if (c.error != null) s += "\n  asks: " + c.error;
        return s;
    }

    public static void main(String[] args) throws Exception {
        Indigo indigo = new Indigo(new File("phrasebook.tsv"));
        if (args.length > 0) {
            System.out.println(indigo.hear(String.join(" ", args)));
            return;
        }
        System.out.println("Type what you would say. Empty line to quit.");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        for (;;) {
            System.out.print("\nyou> ");
            System.out.flush();
            String line = in.readLine();
            if (line == null || line.trim().isEmpty()) return;
            System.out.println(indigo.hear(line.trim()));
        }
    }
}
