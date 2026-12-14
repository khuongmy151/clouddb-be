package com.example.clouddbbe.module.database.service;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.module.database.dto.DatabaseLogLine;
import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import com.example.clouddbbe.module.dbconfig.entity.TypeDatabase;
import com.example.clouddbbe.module.dbconfig.repository.TypeDatabaseRepository;
import com.example.clouddbbe.module.user.entity.Role;
import com.example.clouddbbe.module.user.entity.User;
import com.example.clouddbbe.module.user.repository.UserRepository;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

@Slf4j
@Service
public class DatabaseLogService {

    private static final int MAX_LIVE_TAIL = 200;
    private static final int MAX_DOWNLOAD_TAIL = 2000;
    private static final int MAX_SINGLE_LINE_BUFFER = 64 * 1024;
    private static final long HEARTBEAT_INTERVAL_SECONDS = 25L;
    private static final long SSE_MAX_DURATION_MS = 2L * 60 * 60 * 1000; // Trần an toàn 2 giờ
    private static final DateTimeFormatter FILE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final DatabaseRepository databaseRepository;
    private final UserRepository userRepository;
    private final TypeDatabaseRepository typeDatabaseRepository;
    private final DockerClient dockerClient;
    private final DockerClient dockerStreamClient;
    private final DatabaseLogNormalizer logNormalizer;

    private final ScheduledExecutorService heartbeatScheduler = Executors.newScheduledThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "db-log-sse-heartbeat");
        thread.setDaemon(true);
        return thread;
    });

    public DatabaseLogService(
            DatabaseRepository databaseRepository,
            UserRepository userRepository,
            TypeDatabaseRepository typeDatabaseRepository,
            DockerClient dockerClient,
            @Qualifier("dockerStreamClient") DockerClient dockerStreamClient,
            DatabaseLogNormalizer logNormalizer
    ) {
        this.databaseRepository = databaseRepository;
        this.userRepository = userRepository;
        this.typeDatabaseRepository = typeDatabaseRepository;
        this.dockerClient = dockerClient;
        this.dockerStreamClient = dockerStreamClient;
        this.logNormalizer = logNormalizer;
    }

    @PreDestroy
    public void shutdownScheduler() {
        heartbeatScheduler.shutdownNow();
    }

    public record DownloadLogResult(String filename, byte[] content) {}

    public SseEmitter streamLogs(String currentUsername, Integer databaseId, int tail) {
        Database db = getAuthorizedDatabaseWithContainer(currentUsername, databaseId);
        InspectContainerResponse inspect = inspectContainerOrThrow(db.getContainerId());
        String engineName = resolveEngineName(db.getIdTypeDB());

        int safeTail = Math.max(1, Math.min(tail, MAX_LIVE_TAIL));
        boolean containerRunning = inspect.getState() != null
                && Boolean.TRUE.equals(inspect.getState().getRunning());

        SseEmitter emitter = new SseEmitter(SSE_MAX_DURATION_MS);
        Object sendLock = new Object();
        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicReference<ResultCallback.Adapter<Frame>> callbackRef = new AtomicReference<>();
        AtomicReference<ScheduledFuture<?>> heartbeatRef = new AtomicReference<>();

        Runnable cleanup = () -> {
            if (closed.compareAndSet(false, true)) {
                ScheduledFuture<?> hb = heartbeatRef.getAndSet(null);
                if (hb != null) {
                    hb.cancel(false);
                }
                ResultCallback.Adapter<Frame> cb = callbackRef.getAndSet(null);
                if (cb != null) {
                    try {
                        cb.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        };

        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            synchronized (sendLock) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                }
            }
        });
        emitter.onError(ex -> cleanup.run());

        // Gửi metadata ban đầu để FE biết đang chạy LIVE hay chỉ xem snapshot (container đã dừng)
        sendEventSafely(
                emitter,
                sendLock,
                closed,
                cleanup,
                "connected",
                Map.of(
                        "live", containerRunning,
                        "engineName", engineName,
                        "tail", safeTail
                )
        );

        // Heartbeat ngầm (SSE comment) mỗi 25s giữ kết nối khi DB rảnh và phát hiện sớm client đã đóng
        if (containerRunning) {
            ScheduledFuture<?> hbFuture = heartbeatScheduler.scheduleAtFixedRate(
                    () -> sendHeartbeatSafely(emitter, sendLock, closed, cleanup),
                    HEARTBEAT_INTERVAL_SECONDS,
                    HEARTBEAT_INTERVAL_SECONDS,
                    TimeUnit.SECONDS
            );
            heartbeatRef.set(hbFuture);
        }

        StringBuilder stdoutBuffer = new StringBuilder();
        StringBuilder stderrBuffer = new StringBuilder();

        Consumer<DatabaseLogLine> emitLine = line ->
                sendEventSafely(emitter, sendLock, closed, cleanup, "log", line);

        ResultCallback.Adapter<Frame> callback = new ResultCallback.Adapter<>() {
            @Override
            public void onNext(Frame frame) {
                if (closed.get() || frame == null || frame.getPayload() == null) {
                    return;
                }
                String stream = frame.getStreamType() == StreamType.STDERR ? "STDERR" : "STDOUT";
                StringBuilder buffer = "STDERR".equals(stream) ? stderrBuffer : stdoutBuffer;
                String chunk = new String(frame.getPayload(), StandardCharsets.UTF_8);

                synchronized (buffer) {
                    buffer.append(chunk);
                    drainLines(buffer, false, engineName, stream, emitLine);
                }
            }

            @Override
            public void onComplete() {
                if (closed.get()) {
                    return;
                }
                synchronized (stdoutBuffer) {
                    drainLines(stdoutBuffer, true, engineName, "STDOUT", emitLine);
                }
                synchronized (stderrBuffer) {
                    drainLines(stderrBuffer, true, engineName, "STDERR", emitLine);
                }

                sendEventSafely(
                        emitter,
                        sendLock,
                        closed,
                        cleanup,
                        "eof",
                        Map.of("message", containerRunning
                                ? "Luồng log đã kết thúc"
                                : "Container đang dừng — đã tải xong các dòng log gần nhất")
                );

                cleanup.run();
                synchronized (sendLock) {
                    try {
                        emitter.complete();
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void onError(Throwable throwable) {
                if (closed.get()) {
                    return;
                }
                log.warn("Ngắt luồng log Docker cho database id={}: {}", databaseId, throwable.getMessage());
                sendEventSafely(
                        emitter,
                        sendLock,
                        closed,
                        cleanup,
                        "log_error",
                        Map.of("message", "Kết nối luồng log bị gián đoạn. Vui lòng thử kết nối lại.")
                );
                cleanup.run();
                synchronized (sendLock) {
                    try {
                        emitter.complete();
                    } catch (Exception ignored) {
                    }
                }
            }
        };

        callbackRef.set(callback);

        try {
            DockerClient targetClient = containerRunning ? dockerStreamClient : dockerClient;
            targetClient.logContainerCmd(db.getContainerId())
                    .withStdOut(true)
                    .withStdErr(true)
                    .withTail(safeTail)
                    .withFollowStream(containerRunning)
                    .exec(callback);
        } catch (Exception e) {
            cleanup.run();
            log.error("Không thể mở luồng log Docker cho dbId={}: {}", databaseId, e.getMessage());
            throw new BusinessException(
                    "Không thể đọc log từ Docker container: " + e.getMessage(),
                    HttpStatus.SERVICE_UNAVAILABLE
            );
        }

        return emitter;
    }

    public DownloadLogResult downloadLogs(String currentUsername, Integer databaseId, int tail) {
        Database db = getAuthorizedDatabaseWithContainer(currentUsername, databaseId);
        inspectContainerOrThrow(db.getContainerId());
        String engineName = resolveEngineName(db.getIdTypeDB());

        int safeTail = Math.max(1, Math.min(tail, MAX_DOWNLOAD_TAIL));
        StringBuilder output = new StringBuilder();
        StringBuilder stdoutBuffer = new StringBuilder();
        StringBuilder stderrBuffer = new StringBuilder();

        Consumer<DatabaseLogLine> appendLine = line -> {
            synchronized (output) {
                output.append(logNormalizer.formatForDownload(line)).append('\n');
            }
        };

        ResultCallback.Adapter<Frame> callback = new ResultCallback.Adapter<>() {
            @Override
            public void onNext(Frame frame) {
                if (frame == null || frame.getPayload() == null) {
                    return;
                }
                String stream = frame.getStreamType() == StreamType.STDERR ? "STDERR" : "STDOUT";
                StringBuilder buffer = "STDERR".equals(stream) ? stderrBuffer : stdoutBuffer;
                buffer.append(new String(frame.getPayload(), StandardCharsets.UTF_8));
                drainLines(buffer, false, engineName, stream, appendLine);
            }
        };

        try {
            dockerClient.logContainerCmd(db.getContainerId())
                    .withStdOut(true)
                    .withStdErr(true)
                    .withTail(safeTail)
                    .withFollowStream(false)
                    .exec(callback)
                    .awaitCompletion(20, TimeUnit.SECONDS);

            drainLines(stdoutBuffer, true, engineName, "STDOUT", appendLine);
            drainLines(stderrBuffer, true, engineName, "STDERR", appendLine);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException("Quá trình tải log bị gián đoạn", HttpStatus.INTERNAL_SERVER_ERROR);
        } catch (Exception e) {
            log.error("Lỗi tải log cho dbId={}: {}", databaseId, e.getMessage());
            throw new BusinessException("Không thể tải log từ Docker Engine: " + e.getMessage(), HttpStatus.SERVICE_UNAVAILABLE);
        } finally {
            try {
                callback.close();
            } catch (Exception ignored) {
            }
        }

        String safeName = db.getName().replaceAll("[^a-zA-Z0-9_-]", "_");
        String filename = safeName + "_" + LocalDateTime.now().format(FILE_TIME_FORMAT) + ".log";
        return new DownloadLogResult(filename, output.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void drainLines(
            StringBuilder buffer,
            boolean flushRemaining,
            String engineName,
            String stream,
            Consumer<DatabaseLogLine> consumer
    ) {
        int newlineIndex;
        while ((newlineIndex = buffer.indexOf("\n")) != -1) {
            String rawLine = buffer.substring(0, newlineIndex);
            buffer.delete(0, newlineIndex + 1);
            emitNormalized(engineName, rawLine, stream, consumer);
        }

        if (buffer.length() > MAX_SINGLE_LINE_BUFFER || (flushRemaining && !buffer.isEmpty())) {
            String remaining = buffer.toString();
            buffer.setLength(0);
            emitNormalized(engineName, remaining, stream, consumer);
        }
    }

    private void emitNormalized(
            String engineName,
            String rawLine,
            String stream,
            Consumer<DatabaseLogLine> consumer
    ) {
        DatabaseLogLine normalized = logNormalizer.normalize(engineName, rawLine, stream);
        if (normalized != null) {
            consumer.accept(normalized);
        }
    }

    private void sendHeartbeatSafely(
            SseEmitter emitter,
            Object sendLock,
            AtomicBoolean closed,
            Runnable cleanup
    ) {
        if (closed.get()) {
            return;
        }
        synchronized (sendLock) {
            if (closed.get()) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException e) {
                cleanup.run();
            }
        }
    }

    private void sendEventSafely(
            SseEmitter emitter,
            Object sendLock,
            AtomicBoolean closed,
            Runnable cleanup,
            String eventName,
            Object payload
    ) {
        if (closed.get()) {
            return;
        }
        synchronized (sendLock) {
            if (closed.get()) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(eventName).data(payload));
            } catch (IOException | IllegalStateException e) {
                cleanup.run();
            }
        }
    }

    private Database getAuthorizedDatabaseWithContainer(String username, Integer databaseId) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new BusinessException("Không tìm thấy người dùng: " + username, HttpStatus.NOT_FOUND));

        Database db = databaseRepository.findByIdAndDeletedAtIsNull(databaseId)
                .orElseThrow(() -> new BusinessException("Không tìm thấy database id=" + databaseId, HttpStatus.NOT_FOUND));

        boolean isOwner = db.getIdUser().equals(user.getId());
        boolean isAdmin = user.getRole() == Role.ADMIN;
        if (!isOwner && !isAdmin) {
            throw new BusinessException("Bạn không có quyền xem log của database này", HttpStatus.FORBIDDEN);
        }

        if (db.getStatus() == DatabaseStatus.FAILED || db.getContainerId() == null || db.getContainerId().isBlank()) {
            throw new BusinessException(
                    "Database này không còn container khả dụng để xem log",
                    HttpStatus.BAD_REQUEST
            );
        }
        return db;
    }

    private InspectContainerResponse inspectContainerOrThrow(String containerId) {
        try {
            return dockerClient.inspectContainerCmd(containerId).exec();
        } catch (NotFoundException e) {
            throw new BusinessException(
                    "Container không còn tồn tại trên Docker Engine",
                    HttpStatus.NOT_FOUND
            );
        } catch (Exception e) {
            log.error("Không thể kiểm tra container {}: {}", containerId, e.getMessage());
            throw new BusinessException(
                    "Không thể kết nối tới Docker Engine để đọc log",
                    HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private String resolveEngineName(Integer idTypeDB) {
        return typeDatabaseRepository.findById(idTypeDB)
                .map(TypeDatabase::getName)
                .orElse("");
    }
}