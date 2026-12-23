# Contributing

Bug reports, ideas and pull requests are welcome. For larger changes, please open an issue first so we can talk about it. The photo mode is meant to stay small, so not every option will fit in.

## Setup

You need JDK 25. `./gradlew runClient` starts the game with the mod, `./gradlew build` creates the jar.

## Testing

`./gradlew runHarness` starts a real game, creates a world, opens the photo mode in several places and uses it with simulated mouse and keyboard input. It prints lines starting with `HARNESS` and ends with `HARNESS DONE`. Screenshots are in `run/min/shots`, photos and videos in `run/min/screenshots`. Please look at them, as the test cannot tell whether a picture looks right.

`./gradlew runHarnessFull` does the same in `run/full`. Put other mods into `run/full/mods` to test with them.

Delete the `saves` folder in the run directory before you start a test again.

## Pull requests

- Keep each one to a single topic and say what you tested.
- Add a screenshot if the picture changes.
- Texts in the game go into `en_us.json`.
- Follow the style of the code around you: tabs, short comments that say why.
