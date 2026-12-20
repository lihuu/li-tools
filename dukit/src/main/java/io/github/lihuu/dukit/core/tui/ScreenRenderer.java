package io.github.lihuu.dukit.core.tui;

import io.github.lihuu.dukit.core.delete.DeletePlan;
import io.github.lihuu.dukit.core.model.DirEntry;
import io.github.lihuu.dukit.core.model.FileEntry;
import io.github.lihuu.dukit.core.model.TreeEntry;
import io.github.lihuu.dukit.core.report.HumanBytes;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns {@link TuiState} into the exact lines a full-screen frame shows.
 *
 * <p>Pure: no terminal, no clock, no I/O. Given the same state and size it returns the same
 * lines, which is what makes the layout testable without a TTY.
 *
 * <p>Width is always measured on plain text and styling is applied last. ANSI escapes are
 * bytes, not columns; measuring a styled string would truncate lines that fit perfectly well
 * on screen.
 */
public final class ScreenRenderer {
    /** Terminal row (counting from 1) of the status line under the header. */
    public static final int STATUS_ROW = 3;

    private static final String RESET = "\033[0m";
    private static final String REVERSE = "\033[7m";
    private static final String BOLD = "\033[1m";
    private static final String DIM = "\033[90m";

    private final boolean color;

    public ScreenRenderer(boolean color) {
        this.color = color;
    }

    /**
     * @param width  terminal columns
     * @param height terminal rows
     * @return one string per row, top to bottom, each fitting the width once styling is
     *         stripped
     */
    public @NotNull List<String> render(@NotNull TuiState state, int width, int height) {
        int columns = Math.max(20, width);
        int rows = Math.max(3, height);
        DeletePlan pending = state.pendingDelete();
        if (pending != null) {
            return renderConfirmation(pending, columns, rows);
        }
        List<String> lines = new ArrayList<>(rows);

        DirEntry current = state.current();
        lines.add(style(BOLD, fit(state.currentPath() + "  " + HumanBytes.format(current.diskSize()), columns)));
        String summary = String.format(Locale.US, "%s in own files · %,d directories · %,d files",
                HumanBytes.format(current.ownFileSize()), current.dirCount(), current.fileCount());
        if (state.filesVisible() && !state.files().isEmpty()) {
            summary += state.filesTruncated()
                    ? String.format(Locale.US, " · largest %,d of %,d shown",
                            state.files().size(), state.filesTotal())
                    : String.format(Locale.US, " · %,d files shown", state.files().size());
        }
        lines.add(style(DIM, fit(summary, columns)));
        // A notice takes the separator's row rather than adding one: the frame must stay
        // exactly as tall as the terminal, or every repaint scrolls the header off the top.
        lines.add(status(state.notice(), columns));

        List<TreeEntry> entries = state.entries();
        int listRows = Math.max(1, rows - 4);
        if (entries.isEmpty()) {
            String empty = emptyMessage(state, current);
            lines.add(style(DIM, fit(empty, columns)));
            for (int i = 1; i < listRows; i++) {
                lines.add("");
            }
        } else {
            int first = Math.min(state.scroll(), Math.max(0, entries.size() - 1));
            for (int row = 0; row < listRows; row++) {
                int index = first + row;
                if (index >= entries.size()) {
                    lines.add("");
                    continue;
                }
                lines.add(entryLine(entries, index, state.selected() == index, current.diskSize(), columns));
            }
        }

        lines.add(style(DIM, footer(state, entries.size(), columns)));
        return lines;
    }

    /**
     * The confirmation page is the dry run: it shows exactly what will move and where, and
     * nothing happens until {@code y}.
     */
    private @NotNull List<String> renderConfirmation(@NotNull DeletePlan plan, int columns, int rows) {
        List<String> lines = new ArrayList<>(rows);
        lines.add(style(BOLD, fit("Move to Trash?", columns)));
        lines.add("");
        lines.add(fit("  " + plan.path(), columns));
        lines.add(style(DIM, fit(String.format(Locale.US, "  %s · %,d files · %,d directories",
                HumanBytes.format(plan.size()), plan.files(), plan.directories()), columns)));
        lines.add(style(DIM, fit("  → " + plan.trash().display(), columns)));
        lines.add("");
        lines.add(style(DIM, fit("  Space is reclaimed only after the Trash is emptied.", columns)));
        while (lines.size() < rows - 1) {
            lines.add("");
        }
        lines.add(style(BOLD, fit("  [y] move to Trash    [n] or Esc cancel", columns)));
        return lines;
    }

    private @NotNull String entryLine(@NotNull List<TreeEntry> entries, int index,
            boolean selected, long parentSize, int columns) {
        TreeEntry entry = entries.get(index);
        double percent = parentSize > 0 ? 100.0 * entry.diskSize() / parentSize : 0.0;
        String prefix = String.format(Locale.US, "%s %3d  %9s  %5.1f%%  ",
                selected ? "▶" : " ", index + 1, HumanBytes.format(entry.diskSize()), percent);
        String label = entry instanceof DirEntry ? entry.name() + "/" : entry.name();
        String line = fit(prefix + label, columns);
        if (selected && color) {
            return REVERSE + padRight(line, columns) + RESET;
        }
        if (entry instanceof FileEntry && color) {
            return DIM + line + RESET;
        }
        return line;
    }

    /**
     * Says what the empty list means. The three cases are genuinely different: nothing at all
     * below this directory, files but no subdirectories, and subdirectories the user has not
     * expanded the files of.
     */
    private static @NotNull String emptyMessage(@NotNull TuiState state, @NotNull DirEntry current) {
        if (current.children().isEmpty() && current.ownFileCount() == 0) {
            return "  (empty)";
        }
        return state.filesVisible() ? "  (no files)" : "  (no subdirectories)";
    }

    /**
     * The row under the header, styled the way the frame draws it: a status message, or the
     * plain separator when there is none. The frame uses it for a notice; a caller that
     * rewrites the row while the loop is otherwise busy — a refresh that is scanning — gets
     * the same look, and never a line long enough to wrap.
     *
     * @param text the status, or {@code null} for the separator
     */
    public @NotNull String status(@Nullable String text, int columns) {
        int width = Math.max(20, columns);
        return style(DIM, text == null ? "─".repeat(width) : fit("  " + text, width));
    }

    private @NotNull String footer(@NotNull TuiState state, int count, int columns) {
        String position = count == 0 ? "0/0" : (state.selected() + 1) + "/" + count;
        // The arrow and Enter gestures explain themselves; when the row is too narrow they
        // are the first to go, so the letter keys — which nothing on screen speaks for —
        // stay, and quit is always among them.
        List<String> hints = new ArrayList<>(List.of("↑↓ move", "⏎ enter", "⌫ back",
                "s sort(" + state.sortKey().label() + ")", "d delete", "t files(" + filesMode(state) + ")",
                "r refresh", "q quit"));
        int room = Math.max(0, columns - position.length() - 1);
        String help = String.join("  ", hints);
        while (help.length() > room && hints.size() > 1) {
            hints.remove(0);
            help = String.join("  ", hints);
        }
        return fit(padRight(help, room) + " " + position, columns);
    }

    /**
     * A directory without subdirectories always shows its files, so its toggle reads
     * {@code auto} rather than pretending the user could turn them off.
     */
    private static @NotNull String filesMode(@NotNull TuiState state) {
        if (state.current().children().isEmpty()) {
            return "auto";
        }
        return state.showFiles() ? "on" : "off";
    }

    private @NotNull String style(@NotNull String code, @NotNull String text) {
        return color ? code + text + RESET : text;
    }

    /**
     * Truncates plain text to a column width, marking the cut so a shortened name is not
     * mistaken for a real one.
     */
    private static @NotNull String truncate(@NotNull String text, int width) {
        if (text.length() <= width) {
            return text;
        }
        if (width <= 1) {
            return text.substring(0, width);
        }
        return text.substring(0, width - 1) + "…";
    }

    private static @NotNull String padRight(@NotNull String text, int width) {
        if (text.length() >= width) {
            return text;
        }
        return text + " ".repeat(width - text.length());
    }

    private static @NotNull String fit(@NotNull String text, int width) {
        return text.length() > width ? truncate(text, width) : text;
    }
}
