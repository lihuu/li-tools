package io.github.lihuu.dukit.core.browse;

import io.github.lihuu.dukit.core.delete.DeleteException;
import io.github.lihuu.dukit.core.delete.TreeUpdater;
import io.github.lihuu.dukit.core.model.DirEntry;
import io.github.lihuu.dukit.core.model.ScanResult;
import io.github.lihuu.dukit.core.report.HumanBytes;
import io.github.lihuu.dukit.core.scan.DirectoryLister;
import io.github.lihuu.dukit.core.scan.DirectoryScanner;
import io.github.lihuu.dukit.core.scan.Exclusions;
import io.github.lihuu.dukit.core.scan.ProgressListener;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Rescans the directory on screen and splices the fresh subtree into the finished scan.
 *
 * <p>Only that subtree is read again. Nothing outside it is rebuilt, every ancestor changes
 * by the difference between its stale child and the fresh one, and refreshing the scan root
 * is a complete rescan. The rescan applies the scan's excludes and keeps the browsers' file
 * preview, so the result is indistinguishable from a tree scanned in one go.
 */
public final class Refresher {
    private Refresher() {}

    /**
     * @param directory the directory to rescan: the scan root or one below it
     * @param progress  receives the rescan's progress, from the scanner's worker threads
     * @throws IOException when {@code directory} can no longer be read; {@code scan} is left
     *                     untouched either way
     */
    public static @NotNull ScanResult refresh(@NotNull ScanResult scan, @NotNull Path directory,
            @NotNull Exclusions exclusions, @NotNull ProgressListener progress) throws IOException, DeleteException {
        ScanResult fresh = new DirectoryScanner(exclusions).scan(directory, progress, DirectoryLister.PREVIEW_FILES);
        return TreeUpdater.replace(scan, directory, fresh.root(), fresh.errors());
    }

    /**
     * What a refresh changed, for a status line: the directory's size and file count before
     * and after. The count matters as much as the size — removing one small file leaves the
     * occupied size where it was, and a status line that only showed sizes would read as if
     * nothing had happened.
     */
    public static @NotNull String outcome(@NotNull DirEntry before, @NotNull DirEntry after) {
        return String.format(Locale.US, "%s → %s · %,d → %,d files",
                HumanBytes.format(before.diskSize()), HumanBytes.format(after.diskSize()),
                before.fileCount(), after.fileCount());
    }
}
