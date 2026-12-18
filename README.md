# AI Game Master (EECS3311 course project)

A single-player, D&D-inspired text RPG for one to four characters. An AI game
master writes the scenario and narrates the story. Deterministic Java code owns
the rules, dice and game state: the AI proposes, the engine decides.

Every adventure has one fixed **objective** and lasts at most **20 turns**. Reach
the objective before the turns run out (or the party falls) and the story ends
in victory or defeat. It works as a Swing GUI and as a command-line game, both
built on the same `GameFacade`.

## Prerequisites
- JDK 17 or newer
- Maven 3.9 or newer
- Credentials for an OpenAI-compatible LLM service with a chat-completions endpoint.

## Setup
1. Clone the repository and open it in your IDE (or a terminal).
2. Copy `.env.example` to `.env`.
3. Edit `.env` and enter your own values for your chosen OpenAI-compatible provider:
   ```
   LLM_API_KEY=your key here
   LLM_MODEL=your model name
   LLM_BASE_URL=https://your-provider.example/v1
   ```
   `.env` is listed in `.gitignore`. Never commit it, and never put a real key
   in `.env.example`.
4. Dependencies (JUnit, Gson) are downloaded by Maven on the first build.

## Build and test
    mvn test

The tests use scripted dice and a fake model, so they need no network and no key.

## Run
Swing GUI (run from the project folder, where `.env` is):

    mvn -q compile exec:java -Dexec.mainClass=gamemaster.gui.GuiApp

or run `gamemaster.gui.GuiApp` from your IDE.

Command-line game:

    mvn -q compile exec:java

or run `gamemaster.cli.CliApp` from your IDE.

### Runnable jar and batch mode
Build the jar with `mvn package` (this runs the tests too). `target/AIGameMaster.jar` starts the
GUI by default; options choose the command-line game:

| Option | Meaning |
|---|---|
| (none) | start the graphical game |
| `-cli` | command-line game, commands typed on the keyboard |
| `-input <file>` | command-line game that runs the commands in `<file>`, one per line (`#` lines are comments). It ends at the end of the file or at `/quit`. |
| `-output <file>` | also write everything the command line prints to `<file>` |
| `-LLMAPI` | use the OpenAI-compatible model API set in `.env` (the default; accepted so the command line can be written explicitly) |
| `-help` | print the options |

Working example (needs `.env` with a key, see Setup):

    java -jar target/AIGameMaster.jar -LLMAPI -input examples/task.txt -output result.txt

`examples/task.txt` builds a two-hero party, starts a short demo adventure and plays a few turns.
The commands are echoed after each prompt, so `result.txt` reads like a transcript: the narration
comes from the model, the `[rules]` lines come from the engine. Standard input also works:
`java -jar target/AIGameMaster.jar -cli < examples/task.txt`.

To check that your key and model work without playing, run `gamemaster.ai.LiveCheck`
from your IDE. It makes one real model call and prints a generated scenario.

### Evaluation session

KUMA runs the agent with `java -jar my-agent.jar --eval-session`. The process reads
UTF-8 JSON Lines until stdin reaches EOF and keeps one game alive for all Inputs in
that Case. Each request has `id`, `input` and `otlp`; each response is one JSON line
with the matching `id`, the actual answer in `output`, and
`telemetry_export_ok` (`false` unless trace delivery is verified). Stdout contains
only response JSON; diagnostics go to stderr.

Build the jar from this repository with `mvn package`. Set `LLM_API_KEY`,
`LLM_MODEL` and `LLM_BASE_URL` in the PowerShell environment before Docker runs;
KUMA credentials are supplied to the Python runner, not the Java agent. From
`course-demo`, copy the built jar, build the template image and run a local
preflight (which does not submit a KUMA Case):

```powershell
Copy-Item <repo-path>\target\AIGameMaster.jar .\my-agent.jar
docker build -t java-agent-eval:course .
$env:PREFLIGHT_INPUTS = '["/add Fighter Brenna","/start haunted grove","Brenna studies the goblin"]'
docker run --rm -e PREFLIGHT_INPUTS -e LLM_API_KEY -e LLM_MODEL -e LLM_BASE_URL `
  --mount "type=bind,source=$($PWD.Path)/results,target=/results" `
  java-agent-eval:course python preflight.py
```

Use `README.md` together with the template's `READ-ME-FIRST.txt` and `KUMA-Guide.pdf`
for the full course workflow. The bundled template example should be run first
from `course-demo` as described in `READ-ME-FIRST.txt`.

## Double-click version (Windows)
Run `build-exe.bat` from the project folder (needs the JDK and Maven). It builds
`target/AIGameMaster.jar` (a runnable jar: `java -jar target/AIGameMaster.jar`) and then
uses `jpackage` to make `dist\AI Game Master\AI Game Master.exe`, which bundles its own
Java, so it starts with a double-click. The script copies your `.env` next to the exe;
the game also looks for `.env` in its own folder. Do not share or commit the `dist` folder,
because it contains your key. Saved games go to a `saves` folder next to where the game starts.

## How to play
1. **Build a party** of one to four heroes. Pick a class (Fighter, Rogue or Wizard)
   and a name, or spend 20 stat points on a custom hero.
2. **Start an adventure** with an optional theme. The AI writes the scenario, the
   opening scene, a fixed objective and any enemies.
3. **Read the objective screen** (GUI). The turn counter (`TURN n / 20`) and the
   objective stay at the top of the play screen.
4. **Act.** Type what your party does, or use the Battle menu in combat.
5. **The story ends** when the AI concludes it, the party is defeated, or the turn
   limit is reached. The engine itself guarantees the ending at turn 20.

### Rules at a glance
- Each hero has four attacks, each with its own damage die and to-hit bonus.
  Click a hero's card, or use `/party` (which also shows the odds against the current enemy), to see them.
- A natural 20 is a critical hit (always hits, doubled damage dice). A natural 1
  is a fumble (always misses).
- Naming a move the hero does not have makes the attempt fail and wastes the turn.
- The `[rules]` lines in the story show what the engine actually rolled and changed.
  The AI only narrates and requests actions through tools.
- A failed model call is rolled back, so a turn is never half applied.

### GUI features
- **Party and enemy cards** show health bars; click a card to see abilities,
  modifiers, HP, AC and attacks.
- **Battle menu** (combat only): pick each hero's attack and target from menus,
  then press Fight! Each choice shows a strength badge (Weak, Fair, Strong, Very strong),
  the hit chance and the damage range against that target. Switch back with "Type instead".
- **Title screen:** the first screen is an animated pixel-art cover (a hero party of
  fighter, rogue and wizard against a gang of monsters) with New game, Load game,
  Settings and Quit, plus a Demo mode checkbox. It has a dusk version for dark mode and a
  sunny version for light mode. Arrow keys and Enter work; "Main menu" during play returns to it.
- **Story acts:** a normal adventure has three acts: an investigation (the hero must succeed at a roll), a complication with a fight against a minor foe, and a showdown with the boss. The game engine tracks the acts, the boss cannot appear before the last one, and the current act is shown beside the objective (and in `/status`). Demo mode skips the acts.
- **Pixel-style menus:** the setup and briefing screens sit on the same blurred, animated scene as the title screen, with framed panels, pixel lettering and pixel buttons. Settings, Sound, Save, Load, Custom stats, the unsaved-progress warnings and the hero detail pop-up use the same look instead of the standard system dialogs.
- **Encounter budget and fail-forward:** the engine limits how many enemies can be on the field and how much total health they have for the party's size, and a failed check always moves the story on (the next difficulty drops after two failures in a row).
- **Status effects:** Wizard Fire Bolt burns, Wizard Frost Ray chills and Rogue Sneak Attack weakens the target for 2 turns; some enemies can do the same to a hero. The engine applies, counts down and clears them; cards show small icons for them with the turns left. Defeated enemies move to the bottom of the list.
- **Healing Light:** wizards can heal the whole party twice per adventure (battle menu or the `heal_party` tool).
- **Rules screen:** the RULES button on the title menu (or Help > Rules, F1; `/rules` in the CLI) explains the turn loop, acts, checks, combat and healing.
- **Card reactions:** hero and enemy cards shake, flash and show floating damage numbers and a short speech bubble when they are hit, miss, crit, heal or fall; heroes cheer on victory.
- **Undo**, **Save**, **Load** and **Main menu** buttons (the menu warns about
  unsaved progress; closing the window does too).
- **View menu:** dark and light mode (Ctrl+D / Ctrl+L), remembered between runs.
- **Settings** (title screen button or menu bar): dark or light mode, demo mode and sound.
- **Settings menu:**
  - *Sound...* sets music volume, effects volume and mute (remembered).
  - *Demo mode: 5 turns, one easy enemy* makes the next adventure last 5 turns with a
    single weak enemy whose defeat is the objective, so a quick victory (or a defeat) can
    be shown. It still uses the real model.
- **Sound:** button clicks, menu music, and victory and defeat jingles. All sounds
  are generated in code; no audio files are needed. If the computer has no sound
  device the game simply stays silent.
- The status line shows how many model calls and tokens the session has used.

### Command-line example
Anything that is not a command is treated as what your party does.

    setup> /add Fighter Brenna
    setup> /add Wizard Mira
    setup> /start willow grove
    > Brenna: Power Strike on the wolf
    (narration from the AI game master)
      [rules] attack: Brenna hits Shadow Wolf with Power Strike (rolled 17 vs AC 13) for 7 damage. ...
    [Turn 1/20] Party: Brenna 21/24 | Mira 20/20   Enemies: Shadow Wolf 5/12
    > /save mygame

Commands: `/add <Fighter|Wizard|Rogue> <name>`, `/custom <class> <name>` (spend 20 stat
points yourself), `/remove <name>`, `/party`, `/start [theme]`, `/status`, `/undo`,
`/save <name>`, `/load <name>`, `/saves`, `/new` (abandon the adventure and go back to
setup), `/demo [off]` (demo mode: 5 turns and one weak enemy), `/turns <n>` (turn limit for the next adventure, 1-20),
`/usage` (model calls and tokens used), `/help`, `/quit`.

## Rate limits and costs
- If the service answers "too many requests" (HTTP 429), the game waits for the time
  the service asks for (up to 65 s per wait, up to 6 retries, 150 s in total) and then
  resends the same request. The GUI shows a countdown and a **Stop waiting** button;
  the command line prints the countdown.
- If the service asks for a much longer wait, that is a daily limit: the game stops
  retrying and tells you so. Wait for the limit to reset, or change `LLM_MODEL`,
  `LLM_BASE_URL` and `LLM_API_KEY` in `.env`.
- A turn makes several model calls, each carrying the prompt, story memory and game
  state. Free tiers with small per-minute token limits can be reached quickly;
  `/usage` (CLI) or the status line (GUI) shows what you have used.

## Project layout
| Package | Contents |
|---|---|
| `gamemaster.model` | Characters, classes, party, monsters, weapons, `CharacterFactory` |
| `gamemaster.rules` | `RuleEngine` (ability checks, attacks, critical hits, damage, saving throws) and the `Dice` interface |
| `gamemaster.game` | `GameState`, game phases, player actions with undo, `GameEngine`, `Scenario` |
| `gamemaster.llm` | `LLMClient`, `OpenAIClient` (with rate-limit retry and token counting), `LLMConfig`, `ChatMessage` |
| `gamemaster.ai` | Scenario generation, the agent loop (`AgentOrchestrator`), tools (`ToolRegistry`), `StateDescriber`, name matching (`Lookup`) and story memory (`MemoryManager`) |
| `gamemaster.app` | `GameFacade`, the single entry point used by the CLI and GUI |
| `gamemaster.cli` | `CliSession` and `CliApp`, the command-line game |
| `gamemaster.gui` | Swing GUI: `GuiApp`, `MainWindow`, `AppPanel`, `CoverPanel`, `CoverArt`, `PixelFont`, `SettingsDialog`, `SetupPanel`, `BriefingPanel`, `GamePanel` (a `GameView`), `BattlePanel`, `SoundDialog`, `GuiTheme` |
| `gamemaster.audio` | `ToneSynth` (generates the sounds) and `Sound` (plays them) |
| `gamemaster.save` | `SaveRepository` and `SaveService` for saving and loading games |

## Design patterns in the code
- **Factory Method:** `CharacterFactory` builds characters from classes or custom stat choices.
- **State:** `GamePhase` with `SetupPhase`, `StoryPhase`, `CombatPhase`, `EndedPhase`.
- **Command:** `Action` with `AttackAction`, `AbilityCheckAction`, `FleeAction`, and `ActionHistory` for undo.
- **Observer:** `GameState` notifies attached `GameView`s on every change.
- **Adapter:** `LLMClient` with `OpenAIClient` adapts any OpenAI-compatible service.
- **Facade:** `GameFacade` hides the engine, AI agent, memory and saving behind a few methods.
- **Memento:** `GameSnapshot` (memento), `GameState` (originator) and `SaveRepository` (caretaker) save and restore a game.

UMLet diagrams (`.uxf`) of the classes and of one game turn are in the repository.

## Status
All planned features are implemented: characters and party, dice rules with critical
hits, monsters, the game engine with phases and undo, AI scenario generation with a
fixed objective and turn limit, the AI agent loop with tools and story memory, save and
load, the facade, the command-line game, the Swing GUI (battle menu, card stats, dark
and light mode, sound, demo mode) and automatic rate-limit handling.

Known limitations:
- The story is written by a language model, so narration quality varies, and it can
  occasionally describe something the rules did not do. The `[rules]` lines are
  always the truth.
- Free model tiers may rate-limit long sessions (see above).
- Sound quality is basic because all sounds are generated in code.
- Saved games are written to a `saves/` folder, which is ignored by git.

See `CHANGES.md` for every difference from the Stage 1 design.
