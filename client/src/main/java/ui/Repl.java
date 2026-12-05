package ui;

import client.ClientException;
import client.Command;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public class Repl {
    private final BufferedReader input;
    private final PrintWriter output;
    private final CommandHandler handler;
    private final CommandParser parser = new CommandParser();
    private final Object outputLock = new Object();
    private volatile boolean waitingForLine;
    private volatile String activeFieldPrompt;

    public Repl(Reader input, PrintWriter output, CommandHandler handler) {
        this.input = new BufferedReader(input);
        this.output = output;
        this.handler = handler;
    }

    public void run() {
        handler.setAsyncOutput(this::printAsync);
        handler.setPrompter(prompt -> readLine(prompt, true));
        printlnSync("Welcome to 240 Chess! Type help to see available commands.");
        while (true) {
            String line = readLine(handler.prompt(), false);
            if (line == null) {
                break;
            }
            if (line.isBlank()) {
                continue;
            }
            Command command;
            try {
                command = parser.parse(line);
            } catch (IllegalArgumentException exception) {
                printlnSync(exception.getMessage());
                continue;
            }
            if (!handler.availableCommands().contains(command.type())) {
                printlnSync(handler.unavailableCommandMessage(command.type()));
                continue;
            }
            if (command.type() == Command.Type.QUIT) {
                break;
            }
            if (command.type() == Command.Type.HELP) {
                printHelp();
            } else if (!execute(command)) {
                break;
            }
        }
        handler.exit();
        printlnSync("Goodbye!");
    }

    public void printAsync(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        synchronized (outputLock) {
            if (waitingForLine) {
                output.println();
            }
            output.println(text);
            if (waitingForLine) {
                String prompt = activeFieldPrompt != null ? activeFieldPrompt : handler.prompt();
                if (!prompt.isEmpty()) {
                    output.print(prompt);
                }
            }
            output.flush();
        }
    }

    private boolean execute(Command command) {
        List<String> arguments = new ArrayList<>(command.arguments());
        if (arguments.isEmpty()) {
            for (String field : command.type().fields()) {
                String value = readField(field);
                if (value == null) {
                    return false;
                }
                arguments.add(value);
            }
        }
        try {
            String response = handler.execute(new Command(command.type(), arguments));
            if (!response.isBlank()) {
                printlnSync(response);
            }
        } catch (ClientException exception) {
            printlnSync(exception.getMessage());
        }
        return true;
    }

    private String readField(String field) {
        while (true) {
            String value = readLine(field + ": ", true);
            if (value == null || !value.isBlank()) {
                return value;
            }
            printlnSync("Please enter a value.");
        }
    }

    private String readLine(String prompt, boolean fieldPrompt) {
        synchronized (outputLock) {
            waitingForLine = true;
            activeFieldPrompt = fieldPrompt ? prompt : null;
            output.print(prompt);
            output.flush();
        }
        try {
            String line = input.readLine();
            synchronized (outputLock) {
                waitingForLine = false;
                activeFieldPrompt = null;
                if (line == null) {
                    output.println();
                    output.flush();
                }
            }
            return line;
        } catch (IOException exception) {
            synchronized (outputLock) {
                waitingForLine = false;
                activeFieldPrompt = null;
                output.println("Unable to read input. Please restart the client.");
                output.flush();
            }
            return null;
        }
    }

    private void printHelp() {
        List<Command.Type> commands = handler.availableCommands();
        synchronized (outputLock) {
            for (Command.Type type : commands) {
                output.println("  " + type.usage() + " - " + type.description());
            }
            if (commands.stream().anyMatch(type -> !type.fields().isEmpty())) {
                output.println("Enter a command without arguments to be prompted for its fields.");
                output.println("Use double quotes around fields containing spaces.");
            }
            output.flush();
        }
    }

    private void printlnSync(String line) {
        synchronized (outputLock) {
            output.println(line);
            output.flush();
        }
    }

    @FunctionalInterface
    public interface Prompter {
        String prompt(String label);
    }

    @FunctionalInterface
    public interface CommandHandler {
        String execute(Command command) throws ClientException;

        default List<Command.Type> availableCommands() {
            return List.of(Command.Type.values());
        }

        default String unavailableCommandMessage(Command.Type type) {
            return "That command is unavailable here. Type help to see available commands.";
        }

        default String prompt() {
            return "chess> ";
        }

        default void setAsyncOutput(Consumer<String> asyncOutput) {
        }

        default void setPrompter(Prompter prompter) {
        }

        default void exit() {
        }
    }
}
