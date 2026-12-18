package gamemaster;

/** Entry point of the jar: the GUI by default, the command-line game with -cli or -input. */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--eval-session".equals(args[0])) {
            gamemaster.eval.EvalSession.main(args);
            return;
        }
        // Keep the evaluation path independent of Swing class loading.
        gamemaster.cli.CliOptions options;
        try {
            options = gamemaster.cli.CliOptions.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        if (options.help) {
            System.out.println(gamemaster.cli.CliOptions.USAGE);
        } else if (options.cli) {
            gamemaster.cli.CliApp.run(options);
        } else {
            // Delay GUI loading so --eval-session works in a headless container.
            Class.forName("gamemaster.gui.GuiApp").getMethod("main", String[].class).invoke(null, (Object) args);
        }
    }
}
