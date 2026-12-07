package dev.webfx.platform.secret;

import javax.swing.*;
import java.awt.*;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Asks the person at the keyboard for a secret value, without it appearing on screen.
 *
 * <p>Two ways are available, and which one is tried first depends on where the caller runs:
 * <ul>
 *     <li>{@link Preference#DIALOG_FIRST} for an application started by an IDE: its run console is
 *     not a terminal and echoes what is typed, so a password dialog is the only masked option.</li>
 *     <li>{@link Preference#TERMINAL_FIRST} for a command line tool, which normally runs in a real
 *     terminal, where a prompt with the echo off is both masked and expected.</li>
 * </ul>
 * With no desktop and no terminal (ex: a container started without one), nothing is asked and null is
 * returned, so a caller can report the problem instead of waiting for an answer that can never come.
 * Note that a terminal IS a terminal wherever it is attached: a container run interactively will ask,
 * and wait for as long as it takes - there is no timeout, because the person typing may need a while.
 *
 * <p><b>Never prompting.</b> {@value #ENVIRONMENT_VARIABLE}{@code =never} turns every prompt off, desktop or not: a
 * launch nobody is watching (an agent, a script) then fails at once with a reason, instead of opening a dialog on
 * somebody's screen and waiting. The dialog is not only a wait: whoever answers it hands the secret to whatever
 * process asked, so a process started by an automated session must not be able to ask. It is an environment
 * variable rather than a system property so that it can be set once for a whole environment, and inherited by
 * every process started there, rather than remembered on each command line. Only {@code never} is recognised.
 *
 * @author Bruno Salmon
 */
public final class SecretPrompt {

    public enum Preference { DIALOG_FIRST, TERMINAL_FIRST }

    /** Set to {@code never} to turn every prompt off (see the class description). */
    public static final String ENVIRONMENT_VARIABLE = "WEBFX_PROMPT";

    private SecretPrompt() {}

    /** Whether prompting is turned off by {@value #ENVIRONMENT_VARIABLE}{@code =never}. */
    public static boolean isDisabled() {
        String value = System.getenv(ENVIRONMENT_VARIABLE);
        return value != null && "never".equalsIgnoreCase(value.trim());
    }

    /**
     * Whether there is any way to ask - false where callers must not wait: prompting turned off, or no desktop and no
     * terminal. {@link #impossibilityReason()} says which, for the caller's message.
     */
    public static boolean isPossible() {
        return !isDisabled() && (hasDesktop() || isTerminal(System.console()));
    }

    /** Why {@link #isPossible()} is false, worded to end a sentence such as "... can't be asked for, as ...". */
    public static String impossibilityReason() {
        return isDisabled() ? "prompts are turned off (" + ENVIRONMENT_VARIABLE + "=never)"
                            : "neither a desktop nor a terminal is available";
    }

    /**
     * @param label what is being asked for, shown to the person (never a secret value itself)
     * @param context lines shown above the field, ex: which database - non-secret values only
     * @return what was typed, to be wiped by the caller, or null if refused, impossible or turned off
     */
    public static char[] ask(String label, List<String> context, Preference preference) {
        if (isDisabled()) // checked here too, so that a caller that didn't ask isPossible() first still can't prompt
            return null;
        List<String> contextLines = context == null ? List.of() : context;
        boolean desktop = hasDesktop();
        if (desktop && preference == Preference.DIALOG_FIRST) {
            Answer answer = askInDialog(label, contextLines);
            if (answer.value() != null || answer.cancelled()) // a refusal is an answer: don't then ask in the terminal
                return answer.value();
        }
        java.io.Console terminal = System.console();
        if (isTerminal(terminal)) {
            contextLines.forEach(line -> terminal.printf("%s%n", line));
            return terminal.readPassword("%s: ", label);
        }
        return desktop ? askInDialog(label, contextLines).value() : null;
    }

    /** What the dialog gave back: a value, or nothing - and whether nothing meant "cancel" or "couldn't open". */
    private record Answer(char[] value, boolean cancelled) {}

    private static Answer askInDialog(String label, List<String> context) {
        char[][] typed = { null };
        boolean[] cancelled = { false };
        Runnable dialogRunnable = () -> {
            JPasswordField passwordField = new JPasswordField(24);
            Box message = Box.createVerticalBox();
            message.add(newPlainLabel(label));
            context.forEach(line -> message.add(newPlainLabel(line)));
            message.add(Box.createVerticalStrut(8));
            message.add(passwordField);
            JOptionPane optionPane = new JOptionPane(message, JOptionPane.QUESTION_MESSAGE, JOptionPane.OK_CANCEL_OPTION) {
                @Override
                public void selectInitialValue() { // Focusing the password field rather than the OK button
                    passwordField.requestFocusInWindow();
                }
            };
            passwordField.addActionListener(e -> optionPane.setValue(JOptionPane.OK_OPTION)); // Enter = OK
            JDialog dialog = optionPane.createDialog(null, label);
            // The application usually has no window of its own, so the dialog would open behind the IDE
            dialog.setAlwaysOnTop(true);
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND))
                Desktop.getDesktop().requestForeground(true);
            dialog.setVisible(true); // Modal, so returns once the dialog is closed
            char[] password = passwordField.getPassword();
            if (Objects.equals(optionPane.getValue(), JOptionPane.OK_OPTION))
                typed[0] = password;
            else {
                Arrays.fill(password, '\0');
                cancelled[0] = true;
            }
            dialog.dispose();
        };
        try {
            if (SwingUtilities.isEventDispatchThread())
                dialogRunnable.run();
            else
                SwingUtilities.invokeAndWait(dialogRunnable);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cancelled[0] = true;
        } catch (InvocationTargetException | RuntimeException | LinkageError | AWTError e) {
            // Ex: a display server that can't be reached after all - not a refusal, so a terminal may still be tried
            return new Answer(null, false);
        }
        return new Answer(typed[0], cancelled[0]);
    }

    private static JLabel newPlainLabel(String text) {
        JLabel label = new JLabel();
        // Displaying values as text, never as HTML. Set before the text, as the label UI reads it on text changes.
        label.putClientProperty("html.disable", Boolean.TRUE);
        label.setText(text);
        return label;
    }

    private static boolean hasDesktop() {
        try {
            return !GraphicsEnvironment.isHeadless();
        } catch (RuntimeException | LinkageError | AWTError e) {
            return false;
        }
    }

    private static boolean isTerminal(java.io.Console console) {
        if (console == null)
            return false;
        try { // Since JDK 22, System.console() is not null even when not attached to a terminal, which isTerminal() tells
            return (Boolean) java.io.Console.class.getMethod("isTerminal").invoke(console);
        } catch (NoSuchMethodException e) { // Before JDK 22, a console is always attached to a terminal
            return true;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }
}
