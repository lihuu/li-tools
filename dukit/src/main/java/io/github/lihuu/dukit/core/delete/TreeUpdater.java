package io.github.lihuu.dukit.core.delete;

import io.github.lihuu.dukit.core.model.DirEntry;
import io.github.lihuu.dukit.core.model.ScanError;
import io.github.lihuu.dukit.core.model.ScanResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reshapes an in-memory scan after the filesystem changed underneath it: removing a deleted
 * subtree, or swapping a rescanned one in where the stale one was. Never touches the disk.
 *
 * <p>Pure: it takes a {@link ScanResult} and an absolute path and returns a new one. Every
 * ancestor is adjusted by the <em>difference</em> between its old child and the rebuilt one,
 * which is what keeps totals consistent for a change several levels down — subtracting the
 * whole child would over-count whenever the changed node is not a direct child of the root.
 */
public final class TreeUpdater {
    private TreeUpdater() {}

    public static @NotNull ScanResult remove(@NotNull ScanResult scan, @NotNull Path target) throws DeleteException {
        return splice(scan, target, null, List.of());
    }

    /**
     * Swaps a rescanned subtree in where the stale one was. The errors recorded under the
     * target give way to the ones the rescan collected, and replacing the scan root swaps the
     * whole tree.
     *
     * @param replacement the rescan's root entry, standing in for {@code target}
     * @param errors      the rescan's read failures
     */
    public static @NotNull ScanResult replace(@NotNull ScanResult scan, @NotNull Path target,
            @NotNull DirEntry replacement, @NotNull List<ScanError> errors) throws DeleteException {
        return splice(scan, target, replacement, errors);
    }

    private static @NotNull ScanResult splice(@NotNull ScanResult scan, @NotNull Path target,
            @Nullable DirEntry replacement, @NotNull List<ScanError> errors) throws DeleteException {
        Path root = scan.path();
        Path absolute = target.toAbsolutePath().normalize();
        if (absolute.equals(root)) {
            if (replacement == null) {
                throw new DeleteException(DeleteException.Reason.ROOT, "cannot remove the scan root: " + root);
            }
            return new ScanResult(root, replacement, errors);
        }
        if (!absolute.startsWith(root)) {
            throw new DeleteException(DeleteException.Reason.NOT_IN_TREE,
                    "not inside the scanned tree: " + absolute);
        }
        List<String> segments = new ArrayList<>();
        for (Path segment : root.relativize(absolute)) {
            segments.add(segment.toString());
        }

        DirEntry updated = removeFrom(scan.root(), segments, 0, replacement);
        List<ScanError> kept = new ArrayList<>(errorsOutside(scan.errors(), absolute));
        kept.addAll(errors);
        return new ScanResult(root, updated, kept);
    }

    private static @NotNull DirEntry removeFrom(@NotNull DirEntry entry, @NotNull List<String> segments, int index,
            @Nullable DirEntry replacement) throws DeleteException {
        String wanted = segments.get(index);
        List<DirEntry> children = new ArrayList<>(entry.children().size());
        boolean found = false;
        long removedSize = 0;
        long removedDiskSize = 0;
        long removedFiles = 0;
        long removedDirectories = 0;
        long removedErrors = 0;

        for (DirEntry child : entry.children()) {
            if (!found && child.name().equals(wanted)) {
                found = true;
                DirEntry rebuilt = index + 1 == segments.size()
                        ? replacement
                        : removeFrom(child, segments, index + 1, replacement);
                if (rebuilt == null) {
                    removedSize = child.size();
                    removedDiskSize = child.diskSize();
                    removedFiles = child.fileCount();
                    removedDirectories = 1 + child.dirCount();
                    removedErrors = child.errorCount();
                } else {
                    removedSize = child.size() - rebuilt.size();
                    removedDiskSize = child.diskSize() - rebuilt.diskSize();
                    removedFiles = child.fileCount() - rebuilt.fileCount();
                    removedDirectories = child.dirCount() - rebuilt.dirCount();
                    removedErrors = child.errorCount() - rebuilt.errorCount();
                    children.add(rebuilt);
                }
                continue;
            }
            children.add(child);
        }

        if (!found) {
            throw new DeleteException(DeleteException.Reason.NOT_FOUND,
                    "no such node in the scanned tree: " + String.join("/", segments));
        }
        return new DirEntry(
                entry.name(),
                entry.diskSize() - removedDiskSize,
                entry.size() - removedSize,
                entry.fileCount() - removedFiles,
                entry.dirCount() - removedDirectories,
                entry.errorCount() - removedErrors,
                entry.ownFileSize(),
                entry.ownFileCount(),
                entry.topFiles(),
                children);
    }

    private static @NotNull List<ScanError> errorsOutside(@NotNull List<ScanError> errors, @NotNull Path target) {
        List<ScanError> kept = new ArrayList<>(errors.size());
        for (ScanError error : errors) {
            if (!error.path().startsWith(target)) {
                kept.add(error);
            }
        }
        return List.copyOf(kept);
    }
}
