package com.vladmihalcea.jboss.hibernate.forum.arquillian;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * <code>ServerLog</code> reads a log file of the server under test ({@code jboss.home/standalone/log}),
 * so the tests can check what was logged while handling a given request.
 *
 * @author Vlad Mihalcea
 */
final class ServerLog {

    private final Path file;

    private long mark;

    private ServerLog(Path file) {
        this.file = file;
    }

    static ServerLog of(String fileName) {
        return new ServerLog(Path.of(System.getProperty("jboss.home"), "standalone", "log", fileName));
    }

    /**
     * Remember the current end of the log file.
     */
    void mark() {
        try {
            mark = Files.exists(file) ? Files.size(file) : 0;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * @return the whole log file content
     */
    String content() {
        return read(0);
    }

    /**
     * @return the lines written since the last {@link #mark()} call
     */
    List<String> linesSinceMark() {
        return read(mark).lines().toList();
    }

    private String read(long offset) {
        if (!Files.exists(file)) {
            throw new IllegalStateException("The [" + file + "] log file does not exist");
        }
        try (RandomAccessFile log = new RandomAccessFile(file.toFile(), "r")) {
            long length = log.length() - offset;
            byte[] content = new byte[(int) Math.max(0, length)];
            log.seek(offset);
            log.readFully(content);
            return new String(content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
