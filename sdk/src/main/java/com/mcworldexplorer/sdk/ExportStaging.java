package com.mcworldexplorer.sdk;

import com.mcworldexplorer.voxel.io.CancellationSignal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/**
 * Shared safe file-stem validation, same-directory temp staging, and atomic commit/rollback helper.
 */
final class ExportStaging implements AutoCloseable {
    private static final Pattern SAFE_BASE_NAME = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

    private record StagedFile(Path tempFile, Path targetFile) {
    }

    private final Path directory;
    private final List<StagedFile> staged = new ArrayList<>();

    private ExportStaging(Path directory) {
        this.directory = directory;
    }

    static String validateBaseName(String baseName) {
        if (baseName == null || baseName.isBlank()) {
            throw new IllegalArgumentException("baseName must not be blank");
        }
        if (!baseName.equals(baseName.trim())
                || ".".equals(baseName)
                || "..".equals(baseName)
                || baseName.contains("..")
                || !SAFE_BASE_NAME.matcher(baseName).matches()) {
            throw new IllegalArgumentException(
                    "Invalid baseName '" + baseName + "': only [A-Za-z0-9._-] without '..' is allowed");
        }
        return baseName;
    }

    static ExportStaging open(Path outputDirectory) throws IOException {
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Path normalized = outputDirectory.toAbsolutePath().normalize();
        if (Files.exists(normalized) && !Files.isDirectory(normalized)) {
            throw new IOException("Export destination is not a directory: " + normalized);
        }
        Files.createDirectories(normalized);
        return new ExportStaging(normalized);
    }

    Path resolveTarget(String fileName) {
        Objects.requireNonNull(fileName, "fileName");
        Path resolved = directory.resolve(fileName).normalize();
        if (!directory.equals(resolved.getParent())) {
            throw new IllegalArgumentException("Resolved export path escapes outputDirectory: " + fileName);
        }
        return resolved;
    }

    Path stage(Path targetFile, String tag) throws IOException {
        Objects.requireNonNull(targetFile, "targetFile");
        Objects.requireNonNull(tag, "tag");
        if (!directory.equals(targetFile.getParent())) {
            throw new IllegalArgumentException("Target file must reside in staging directory: " + targetFile);
        }
        Path tempFile = Files.createTempFile(directory, "." + tag + "_", ".tmp");
        staged.add(new StagedFile(tempFile, targetFile));
        return tempFile;
    }

    void commitAll(CancellationSignal cancellation) throws IOException {
        Objects.requireNonNull(cancellation, "cancellation");
        checkCancelled(cancellation);
        for (int i = 0; i < staged.size(); i++) {
            StagedFile entry = staged.get(i);
            Files.move(entry.tempFile(), entry.targetFile(), StandardCopyOption.REPLACE_EXISTING);
            staged.set(i, null);
        }
        staged.clear();
    }

    @Override
    public void close() {
        for (StagedFile entry : staged) {
            if (entry != null) {
                deleteQuietly(entry.tempFile());
            }
        }
        staged.clear();
    }

    private static void checkCancelled(CancellationSignal cancellation) {
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Export cancelled");
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }
}
