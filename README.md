# AI at Home

**The part that keeps a small voice assistant honest.**

## The problem

We put a tiny AI model on an old phone and asked it for a reminder. It said it had set one. It had not.

Small models mishear, guess, and claim they did things. A bigger model needs a bigger machine.

## The solution

Don't let the model act. Let plain code act, and let the model talk.

1. **Code first.** "volume up", "set a timer for 10 minutes", "rewind 30 seconds" are read by rules. No model, no waiting.
2. **A phrase book.** "If you hear X, do Y." It knows other ways of saying things, and it grows:
   - teach it: `when I say party time, volume up`
   - or let it notice: a sentence it missed, followed by one that worked
3. **A guard.** If the model says "done" when nothing ran, the person is told nothing changed.

The phrase book can only learn things that are easy to undo: sound, music, the screen, the time. Never reminders or lists.

The wake words in the code are "hey indigo", the name our assistant answers to. Change them to yours.

## Try it

You need a Java JDK (version 8 or newer).

```bash
git clone https://github.com/cgomez1365/ai-at-home.git && cd ai-at-home && ./try.sh
```

```
you> speak up
phrase book: music volume "up"

you> set a reminder that christmas is at 11:59 pm
code: remind "christmas" at Thu 11:59 PM

you> model: Sure, done!
shown to the user: I couldn't do that, so nothing was changed.
```

Run the tests with `./test.sh`.

## What is here

| File | Does |
|---|---|
| `CommandRouter.java` | what was said → a command: music, sound, screen, timers, alarms, reminders |
| `Phrasebook.java` | the "if you hear X, do Y" list, teaching, and learning |
| `Guard.java` | stops a model claiming it did something |
| `WakePhrase.java` | wake words for a speech recognizer such as Vosk |
| `VoiceEndpointer.java` | decides when you have finished talking, so you are not cut off |
| `AtHome.java` | the type-and-see program above |

Pure Java, no libraries, and no network calls in this code.

## What is not here, and not proven

- The phone app around this code (microphone, speech models, screen) is not in this repo.
- On our phone it has been tested with computer-generated speech, not yet with people's voices.
- English only. The wording rules are ours; add your own to the phrase book.

## Who

Made by **[Broken Gear Industries](https://brokengearindustries.com)**.

Be the cog in the machine. Tools that work for you.

MIT License.
