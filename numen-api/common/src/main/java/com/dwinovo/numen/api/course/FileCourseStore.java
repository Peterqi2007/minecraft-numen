package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.NumenIo;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * 版本化 JSON 的课程存储：{@code <世界存档>/numen/p3/courses/<companionUuid>.json}。
 *
 * <p>同一同伴的写入按提交顺序串行；先写同目录临时文件并强制刷盘，再原子替换目标，返回真实的提交结果。
 * 写入失败不破坏旧文件，返回 false；调用方据此暂停推进。
 */
public final class FileCourseStore implements CourseStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path dir;
    private final Executor io;
    private final Map<UUID, CompletableFuture<Void>> tails = new ConcurrentHashMap<>();
    /** 未来版本（schemaVersion > 当前）的课程文件：拒绝加载，也拒绝覆盖原文件。 */
    private final java.util.Set<UUID> refused = ConcurrentHashMap.newKeySet();

    public FileCourseStore(Path worldNumenDir) {
        this(worldNumenDir.resolve("p3").resolve("courses"), NumenIo.executor());
    }

    public FileCourseStore(Path dir, Executor io) {
        this.dir = dir;
        this.io = io == null ? Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "numen-course-io");
            t.setDaemon(true);
            return t;
        }) : io;
    }

    public Path fileOf(UUID companion) {
        return dir.resolve(companion.toString() + ".json");
    }

    @Override
    public CompletableFuture<Optional<CourseState>> load(String worldKey, UUID companion) {
        return CompletableFuture.supplyAsync(() -> {
            Path file = fileOf(companion);
            if (!Files.exists(file)) {
                return Optional.empty();
            }
            try {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                int schema = CourseState.schemaVersionOf(o);
                if (schema > CourseState.SCHEMA_VERSION) {
                    refused.add(companion);
                    Constants.LOG.error("[numen-course] refusing to load {}: schemaVersion {} is newer than this build supports ({}); the file is left untouched",
                            file, schema, CourseState.SCHEMA_VERSION);
                    return Optional.empty();
                }
                if (schema != CourseState.SCHEMA_VERSION) {
                    // Q10: v1 与无版本文件不迁移，直接丢弃；不是课程进度真源的 themes.json 另行保留。
                    Constants.LOG.info("[numen-course] discarding {}: schemaVersion {} is not current ({}); starting with an empty course",
                            file, schema, CourseState.SCHEMA_VERSION);
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException deleteFailed) {
                        Constants.LOG.warn("[numen-course] could not delete the old course file {}: {}", file,
                                deleteFailed.toString());
                    }
                    return Optional.empty();
                }
                return Optional.ofNullable(CourseState.fromJson(o, worldKey, companion));
            } catch (RuntimeException | IOException e) {
                Constants.LOG.warn("[numen-course] could not read {}: {}; treating as no saved course",
                        file, e.toString());
                return Optional.empty();
            }
        }, io);
    }

    @Override
    public CompletableFuture<Boolean> save(CourseState state) {
        if (state == null || state.companionUuid == null || state.companionUuid.isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        UUID companion = UUID.fromString(state.companionUuid);
        if (refused.contains(companion)) {
            Constants.LOG.error("[numen-course] refusing to overwrite the newer-version course file of {}", companion);
            return CompletableFuture.completedFuture(false);
        }
        byte[] bytes = GSON.toJson(state.toJson()).getBytes(StandardCharsets.UTF_8);
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        synchronized (tails) {
            CompletableFuture<Void> tail = tails.getOrDefault(companion, CompletableFuture.completedFuture(null));
            CompletableFuture<Void> next = tail.handle((ignored, error) -> null).thenRunAsync(() -> {
                try {
                    writeAtomically(fileOf(companion), bytes);
                    result.complete(true);
                } catch (Throwable e) {
                    Constants.LOG.error("[numen-course] saving the course of {} failed; old state kept: {}",
                            companion, e.toString());
                    result.complete(false);
                }
            }, io);
            tails.put(companion, next);
            next.whenComplete((ignored, error) -> {
                synchronized (tails) {
                    tails.remove(companion, next);
                }
            });
        }
        return result;
    }

    private static void writeAtomically(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        // 目录项也尽量刷一下（Windows 上不支持时忽略）。
        try (FileChannel parent = FileChannel.open(file.toAbsolutePath().getParent(), StandardOpenOption.READ)) {
            parent.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
        }
    }

    /** 同步读，供服务器启动时用。 */
    public Optional<CourseState> loadSync(String worldKey, UUID companion) {
        try {
            return load(worldKey, companion).join();
        } catch (CompletionException e) {
            return Optional.empty();
        }
    }
}
