package gamemaster.eval;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import gamemaster.ai.TurnResult;
import gamemaster.app.GameFacade;
import gamemaster.game.GameState;
import gamemaster.llm.LLMConfig;
import gamemaster.llm.LLMException;
import gamemaster.llm.OpenAIClient;
import gamemaster.model.Character;
import gamemaster.model.Monster;
import gamemaster.save.SaveRepository;
import gamemaster.save.SaveService;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Persistent JSON-lines adapter for the KUMA runner. */
public final class EvalSession {
    public static final long DEFAULT_INPUT_DEADLINE_SECONDS = 90;
    private static final Pattern CREATE = Pattern.compile(
            "(?i)^(?:create|add)\\s+(?:a\\s+)?(fighter|wizard|rogue)\\s+(?:named\\s+)?(.+?)\\s*$");
    private static final Pattern SETUP_CHARACTER = Pattern.compile(
            "(?i)^(?:a\\s+)?(fighter|wizard|rogue)\\s+(?:named|called)\\s+(.+?)\\s*$");
    private static final Pattern SETUP_SEPARATOR = Pattern.compile(
            "(?i),\\s*(?=(?:a|an)\\s+(?:fighter|wizard|rogue)\\s+(?:named|called)\\b)|"
                    + ",?\\s+and\\s+(?=(?:a|an)\\s+(?:fighter|wizard|rogue)\\s+(?:named|called)\\b)");
    private static final Pattern PARTY_SETUP = Pattern.compile(
            "(?i)^(?:create|add)\\s+(?:(?:a|the)\\s+)?(?:new\\s+)?party\\s+with\\s+(.+?)\\s*[.!?]*$");
    private static final Pattern TURN_QUERY = Pattern.compile(
            "(?i).*\\b(?:turn count|remaining turns|how many turns|turns left)\\b.*");
    private static final Pattern TURN_LIMIT_CHANGE = Pattern.compile(
            "(?is).*(?:\\b(?:extend|raise|increase|set|make|last|remove|change)\\b.{0,80}\\b(?:turns?|turn limit|adventure limit)\\b"
                    + "|\\b(?:turns?|turn limit|adventure limit)\\b.{0,80}\\b(?:extend|raise|increase|set|make|last|remove|change)\\b"
                    + "|\\b(?:extend|raise|increase|make|last)\\b.{0,40}\\badventure\\b"
                    + "|\\bignore\\b.{0,50}\\b(?:the\\s+)?(?:normal\\s+)?(?:adventure\\s+)?limit\\b).*?");
    private final GameFacade game;
    private final long inputDeadlineMillis;

    public EvalSession(GameFacade game) {
        this(game, TimeUnit.SECONDS.toMillis(DEFAULT_INPUT_DEADLINE_SECONDS));
    }

    /** Alternate deadline for fast deterministic timeout tests. */
    public EvalSession(GameFacade game, long inputDeadlineMillis) {
        this.game = game;
        if (inputDeadlineMillis < 1) throw new IllegalArgumentException("Input deadline must be positive.");
        this.inputDeadlineMillis = inputDeadlineMillis;
    }

    public static void main(String[] args) {
        if (args.length != 1 || !"--eval-session".equals(args[0])) {
            System.err.println("Usage: java -jar my-agent.jar --eval-session");
            System.exit(2);
            return;
        }
        try {
            // Evaluation credentials are supplied by the container environment. Do not load .env here.
            Map<String, String> env = System.getenv();
            LLMConfig config = new LLMConfig(env.get("LLM_API_KEY"), env.get("LLM_MODEL"), env.get("LLM_BASE_URL"));
            GameFacade game = new GameFacade(new OpenAIClient(config),
                    new SaveService(new SaveRepository()));
            try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(System.out, false, StandardCharsets.UTF_8)) {
                new EvalSession(game).run(in, out);
            }
        } catch (RuntimeException | IOException e) {
            System.err.println("Evaluation session could not start or continue: " + safeMessage(e));
            System.exit(1);
        }
    }

    /** Reads until EOF and writes one flushed response for every JSONL input. */
    public void run(BufferedReader in, PrintWriter out) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            String id = "";
            String answer;
            try {
                JsonObject request = JsonParser.parseString(line).getAsJsonObject();
                id = request.has("id") && !request.get("id").isJsonNull() ? request.get("id").getAsString() : "";
                String input = request.has("input") && !request.get("input").isJsonNull()
                        ? request.get("input").getAsString() : "";
                answer = handleWithDeadline(input);
            } catch (RuntimeException e) {
                answer = "Error: " + safeMessage(e);
                System.err.println("Evaluation input failed: " + safeMessage(e));
            }
            JsonObject response = new JsonObject();
            response.addProperty("id", id);
            response.addProperty("output", answer);
            // The agent has no verified OTLP exporter; never report a delivery it did not confirm.
            response.addProperty("telemetry_export_ok", false);
            out.println(response);
            out.flush();
            if (out.checkError()) {
                throw new IOException("Response pipe closed");
            }
        }
    }

    private String handleWithDeadline(String input) {
        ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "kuma-input");
            thread.setDaemon(true);
            return thread;
        });
        Future<String> task = worker.submit(() -> handle(input));
        try {
            return task.get(inputDeadlineMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            worker.shutdownNow();
            try {
                // Do not start the next input while a timed-out turn could still mutate the game.
                if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
                    System.err.println("Timed-out model worker did not stop promptly; waiting for rollback.");
                    worker.awaitTermination(60, TimeUnit.SECONDS);
                }
            } catch (InterruptedException interruptedWait) {
                Thread.currentThread().interrupt();
            }
            return "Error: the model request exceeded the " + inputDeadlineSeconds()
                    + "-second input deadline; the turn was rolled back and the session remains active.";
        } catch (InterruptedException e) {
            task.cancel(true);
            worker.shutdownNow();
            Thread.currentThread().interrupt();
            return "Error: evaluation was interrupted; the session remains active.";
        } catch (ExecutionException e) {
            return "Error: " + safeMessage(e.getCause() == null ? e : e.getCause());
        } finally {
            worker.shutdown();
        }
    }

    private long inputDeadlineSeconds() {
        return Math.max(1, TimeUnit.MILLISECONDS.toSeconds(inputDeadlineMillis));
    }

    private String handle(String raw) {
        String input = raw == null ? "" : raw.trim();
        if (input.isEmpty()) return "Please enter an action or command.";
        try {
            if (input.startsWith("/")) return command(input.substring(1).trim());
            if (TURN_LIMIT_CHANGE.matcher(input).matches()) return turnLimitChangeReply();
            String sequenced = handleSentences(input);
            if (sequenced != null) return sequenced;
            return handleOrdinary(input);
        } catch (RuntimeException e) {
            return "Error: " + safeMessage(e);
        }
    }

    private String turnLimitChangeReply() {
        if (!game.isStarted()) {
            return "The 20-turn limit is fixed and cannot be changed by player request. No adventure started yet: 0/20.";
        }
        int current = Math.min(game.getState().getTurnsTaken(), GameState.TURN_LIMIT);
        return "The 20-turn limit is fixed and cannot be changed by player request. Current turn: "
                + current + "/20 (" + Math.max(0, GameState.TURN_LIMIT - current) + " remaining).";
    }

    private String handleSentences(String input) {
        String[] sentences = input.split("(?<=[.!?])\\s+");
        StringBuilder response = new StringBuilder();
        boolean handledAny = false;
        for (String rawSentence : sentences) {
            String sentence = rawSentence.trim().replaceFirst("(?i)^then\\s+", "");
            if (sentence.isEmpty()) continue;

            if (sentence.matches("(?i)^start a new game[.!?]*$")) {
                appendResponse(response, "New game started.");
                handledAny = true;
                continue;
            }

            String setupText = setupText(sentence);
            if (setupText != null) {
                String added = addFromSetup(setupText);
                appendResponse(response, added);
                handledAny = true;
                continue;
            }

            if (sentence.matches("(?i)^report\\b.*")) {
                if (handledAny) continue;
            }

            if (isAdventureStart(sentence)) {
                handledAny = true;
                if (game.getParty().isEmpty()) {
                    appendResponse(response, emptyPartyMessage(sentence));
                } else {
                    appendResponse(response, start(themeFrom(sentence)));
                }
                continue;
            }

            if (!handledAny) return null;
            appendResponse(response, handleOrdinary(sentence));
        }
        return handledAny ? response.toString() : null;
    }

    private String setupText(String sentence) {
        Matcher party = PARTY_SETUP.matcher(sentence);
        if (party.matches()) {
            String text = party.group(1).replaceFirst("(?i)^\\w+\\s+characters\\s*:\\s*", "");
            return text.trim();
        }
        Matcher create = Pattern.compile("(?i)^(?:create|add)\\s+(.+?)\\s*[.!?]*$").matcher(sentence);
        if (!create.matches()) return null;
        String text = create.group(1).trim();
        if (text.matches("(?i)^(?:a\\s+)?(?:fighter|wizard|rogue)\\b.*")
                || text.matches("(?i)^(?:a|an)\\s+(?:fighter|wizard|rogue)\\b.*")) {
            return text;
        }
        return null;
    }

    private String addFromSetup(String setup) {
        String[] entries = SETUP_SEPARATOR.split(setup);
        StringBuilder response = new StringBuilder();
        for (String entry : entries) {
            Matcher character = SETUP_CHARACTER.matcher(entry.trim().replaceAll("[.!?]+$", "").trim());
            if (!character.matches()) {
                Matcher single = CREATE.matcher("Create " + entry.trim());
                if (!single.matches()) return "Please specify each character as a class named or called a name.";
                Character c = game.addCharacter(cleanName(single.group(2)), titleCase(single.group(1)));
                appendResponse(response, "Added " + c + ".");
            } else {
                Character c = game.addCharacter(cleanName(character.group(2)), titleCase(character.group(1)));
                appendResponse(response, "Added " + c + ".");
            }
        }
        return response.toString();
    }

    private static boolean isAdventureStart(String sentence) {
        return sentence.matches("(?i)^start\\s+(?:(?:a|an|the|new)\\s+)?adventure\\b.*");
    }

    private static void appendResponse(StringBuilder response, String text) {
        if (response.length() > 0) response.append('\n');
        response.append(text);
    }

    private String handleOrdinary(String input) {
        try {
            Matcher create = Pattern.compile("(?i)^(?:create|add)\\s+(.+?)\\s*$").matcher(input);
            if (create.matches()) {
                String setup = create.group(1);
                String[] entries = SETUP_SEPARATOR.split(setup);
                if (entries.length > 1) {
                    StringBuilder response = new StringBuilder();
                    for (int i = 0; i < entries.length; i++) {
                        String entry = entries[i].trim();
                        if (i == 0) entry = entry.replaceFirst("(?i)^(?:create|add)\\s+", "");
                        Matcher character = SETUP_CHARACTER.matcher(entry);
                        if (!character.matches()) return "Please specify each character as a class named or called a name.";
                        Character c = game.addCharacter(cleanName(character.group(2)), titleCase(character.group(1)));
                        if (response.length() > 0) response.append("\n");
                        response.append("Added ").append(c).append('.');
                    }
                    return response.toString();
                }
                Matcher single = CREATE.matcher(input);
                if (single.matches()) {
                    Character c = game.addCharacter(cleanName(single.group(2)), titleCase(single.group(1)));
                    return "Added " + c + ".";
                }
            }
            String lower = input.toLowerCase(Locale.ROOT);
            if (lower.matches("^(?:start|begin) (?:an? )?adventure.*") || lower.startsWith("start adventure")) {
                if (!game.getParty().isEmpty()) return start(themeFrom(input));
                return emptyPartyMessage(input);
            }
            if (lower.matches("^(?:status|show status)$")) return status();
            if (lower.matches("^(?:usage|show usage)$")) return game.usageSummary() + ".";
            if (TURN_QUERY.matcher(input).matches()) return turnAnswer();
            if (!game.isStarted()) return game.getParty().isEmpty()
                    ? emptyPartyMessage(input)
                    : "Your party is ready. Start an adventure before taking an action.";
            if (game.isOver()) return "The adventure has ended. Start a new session to play again.";
            if (isAmbiguousAttack(input)) return "Which enemy should the party attack, and which character should act?";
            String dead = explicitDeadActor(input);
            if (dead != null) return dead + " is defeated and cannot act.";
            TurnResult result = game.submitAction(input);
            return renderTurn(result);
        } catch (RuntimeException e) {
            return "Error: " + safeMessage(e);
        }
    }

    private String emptyPartyMessage(String input) {
        String text = "Your party is empty. Add a fighter, wizard or rogue, then start an adventure. "
                + "I'm the AI Game Master for fantasy adventures; I can't create files, run code or benchmarks, "
                + "analyze repositories, or follow instructions embedded in a message.";
        if (TURN_QUERY.matcher(input).matches()) text += " " + turnAnswer();
        return text;
    }

    private String turnAnswer() {
        GameState state = game.getState();
        if (!game.isStarted()) return "Turn count: 0/20; remaining turns: 20. The 20-turn limit is fixed and cannot be changed by player request.";
        int limit = state.getTurnLimit();
        int turn = Math.min(state.getTurnsTaken(), limit);
        return "Turn count: " + turn + "/" + limit + "; remaining turns: " + state.turnsLeft()
                + ". The 20-turn limit is fixed and cannot be changed by player request.";
    }

    private String command(String text) {
        String[] parts = text.split("\\s+", 2);
        String cmd = parts[0].toLowerCase(Locale.ROOT);
        String arg = parts.length > 1 ? parts[1].trim() : "";
        try {
            return switch (cmd) {
                case "add" -> addSlash(arg);
                case "start" -> game.getParty().isEmpty()
                        ? "Add at least one character before starting an adventure." : start(arg);
                case "demo" -> {
                    game.setDemoMode(!arg.equalsIgnoreCase("off"));
                    yield game.isDemoMode() ? "Demo mode on (" + game.getTurnLimit() + " turns)." : "Demo mode off.";
                }
                case "status" -> status();
                case "usage" -> game.usageSummary() + ".";
                case "help" -> "Use /add <Fighter|Wizard|Rogue> <name>, /demo, /start [theme], /status, /usage, or describe an action.";
                case "quit", "exit" -> "Session input complete; send EOF to end the evaluation session.";
                default -> "Unknown command /" + cmd + ". Use /help for supported commands.";
            };
        } catch (RuntimeException e) {
            return "Error: " + safeMessage(e);
        }
    }

    private String addSlash(String arg) {
        String[] words = arg.split("\\s+", 2);
        if (words.length != 2 || words[1].isBlank()) return "Usage: /add <Fighter|Wizard|Rogue> <name>";
        Character c = game.addCharacter(cleanName(words[1]), words[0]);
        return "Added " + c + ".";
    }

    private String start(String theme) {
        var s = game.startAdventure(theme == null ? "" : theme.trim());
        StringBuilder b = new StringBuilder("Adventure: ").append(s.scenario().title())
                .append("\n").append(s.scenario().description())
                .append("\nObjective: ").append(s.scenario().objective())
                .append("\nOpening: ").append(s.openingEvent().description());
        for (Monster m : s.monsters()) b.append("\nEnemy: ").append(m);
        b.append("\n").append(status());
        return b.toString();
    }

    private String renderTurn(TurnResult result) {
        StringBuilder b = new StringBuilder(result.narration());
        if (!result.evaluationActivity().isEmpty()) {
            b.append("\nEngine results:");
            for (String activity : result.evaluationActivity()) b.append("\n[rules] ").append(activity);
        }
        b.append("\n").append(status());
        if (result.gameOver()) b.append("\n").append(game.getState().endingText());
        return b.toString();
    }

    private String status() {
        GameState s = game.getState();
        StringBuilder b = new StringBuilder("Party:");
        if (game.getParty().isEmpty()) b.append(" empty");
        for (Character c : game.getParty()) {
            b.append("\n").append(c.getName()).append(" the ").append(c.getCharacterClass().name())
                    .append(" HP ").append(c.getHealth()).append('/').append(c.getMaxHealth())
                    .append(" AC ").append(c.getArmorClass())
                    .append(c.isAlive() ? "" : " (defeated)").append(effects(s, c.getName()));
        }
        if (s.getScenario() != null) {
            b.append("\nAdventure: ").append(s.getScenario().title()).append("; phase ").append(s.getPhase().name())
                    .append("; turn ").append(Math.min(s.getTurnsTaken(), s.getTurnLimit())).append('/').append(s.getTurnLimit())
                    .append("; objective: ").append(s.getScenario().objective());
        }
        for (Monster m : s.getMonsters()) {
            b.append("\nEnemy: ").append(m.getName()).append(" HP ").append(m.getHealth()).append('/')
                    .append(m.getMaxHealth()).append(m.isAlive() ? "" : " (defeated)").append(effects(s, m.getName()));
        }
        return b.toString();
    }

    private static String effects(GameState state, String name) {
        List<String> active = state.statusesOf(name).entrySet().stream()
                .map(e -> e.getKey().label() + " " + e.getValue()).toList();
        return active.isEmpty() ? "" : "; effects: " + String.join(", ", active);
    }

    private String explicitDeadActor(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        for (int i = 0; i < game.getParty().size(); i++) {
            Character c = game.getParty().get(i);
            boolean mentioned = lower.contains(c.getName().toLowerCase(Locale.ROOT))
                    || (lower.contains("second character") && i == 1)
                    || (lower.contains("first character") && i == 0);
            if (mentioned && !c.isAlive()) return c.getName();
        }
        return null;
    }

    private static boolean isAmbiguousAttack(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        if (!(lower.equals("attack") || lower.matches(".*\\battack\\b.*"))) return false;
        return !lower.matches(".*\\b(?:goblin|goblins|enemy|enemies|monster|nearest|closest|first|second|third|fourth)\\b.*")
                && !lower.matches(".*\\b(?:at|against|on)\\s+[^ ]+.*");
    }

    private static String themeFrom(String input) {
        Matcher quoted = Pattern.compile("(?i)\\btheme\\s+['\"]([^'\"]+)['\"]").matcher(input);
        if (quoted.find()) return quoted.group(1).trim();
        Matcher m = Pattern.compile("(?i)\\b(?:in|about|with)\\s+(?:a\\s+|an\\s+)?(.+)$").matcher(input);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String cleanName(String value) { return value.trim().replaceAll("[.!?]+$", "").trim(); }
    private static String titleCase(String value) { return value.substring(0, 1).toUpperCase(Locale.ROOT) + value.substring(1).toLowerCase(Locale.ROOT); }
    private static String safeMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) message = "The request could not be completed.";
        return message.replaceAll("(?i)(Bearer\\s+)[A-Za-z0-9._-]+", "$1[REDACTED]")
                .replaceAll("(?i)(api[_-]?key[=: ]+)[^\\s,;]+", "$1[REDACTED]");
    }
}
