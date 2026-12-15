package com.example.clouddbbe.module.monitoring.service;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import com.example.clouddbbe.module.database.repository.AdminDatabaseProjection;
import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import com.example.clouddbbe.module.monitoring.dto.DatabaseResourcesResponse;
import com.example.clouddbbe.module.monitoring.dto.HostChartResponse;
import com.example.clouddbbe.module.monitoring.dto.HostOverviewResponse;
import com.example.clouddbbe.module.monitoring.dto.SystemMonitoringResponse;
import com.example.clouddbbe.module.monitoring.dto.TopDatabaseResponse;
import com.example.clouddbbe.module.monitoring.entity.ResourcesHistory;
import com.example.clouddbbe.module.monitoring.repository.ResourcesHistoryRepository;
import com.example.clouddbbe.module.user.entity.Role;
import com.example.clouddbbe.module.user.entity.User;
import com.example.clouddbbe.module.user.repository.UserRepository;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.model.CpuStatsConfig;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.MemoryStatsConfig;
import com.github.dockerjava.api.model.Statistics;
import com.github.dockerjava.api.model.StreamType;
import com.sun.management.OperatingSystemMXBean;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Service
@RequiredArgsConstructor
public class MonitoringServiceImpl implements MonitoringService {

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter LABEL_FMT = DateTimeFormatter.ofPattern("HH:mm");
    private static final double BYTES_PER_GB = 1024.0 * 1024.0 * 1024.0;
    private static final double KB_PER_GB = 1024.0 * 1024.0;

    @Value("${app.monitoring.host-max-points:288}")
    private int hostMaxPoints;

    @Value("${app.monitoring.container-stale-minutes:30}")
    private int containerStaleMinutes;

    @Value("${app.monitoring.history-retention-days:7}")
    private int historyRetentionDays;

    @Value("${app.monitoring.docker-stats-timeout-seconds:8}")
    private long dockerStatsTimeoutSeconds;

    @Value("${app.monitoring.docker-storage-timeout-seconds:10}")
    private long dockerStorageTimeoutSeconds;

    private final DatabaseRepository databaseRepository;
    private final UserRepository userRepository;
    private final ResourcesHistoryRepository resourcesHistoryRepository;
    private final DockerClient dockerClient;

    private final Deque<HostSample> hostHistory = new ConcurrentLinkedDeque<>();
    private final AtomicBoolean collectingContainers = new AtomicBoolean(false);
    private final AtomicBoolean collectingStorage = new AtomicBoolean(false);

    private record HostSample(
            LocalDateTime timestamp,
            double cpuPercent,
            double ramPercent,
            double ramUsedGb,
            double ramTotalGb
    ) {}

    @PostConstruct
    public void initInitialSample() {
        recordHostMetricsSnapshot();
    }

    @Override
    public SystemMonitoringResponse getSystemMonitoring(
            int periodHours,
            String sortBy,
            Integer idTypeDB,
            boolean refreshMetrics
    ) {
        if (refreshMetrics) {
            collectAllContainerMetrics();
            collectAllContainerStorage();
        }

        HostSample liveSample = readCurrentHostMetrics();
        if (refreshMetrics || hostHistory.isEmpty()) {
            appendOrReplaceRecentHostSample(liveSample);
        }

        long totalUsers = userRepository.countByDeletedAtIsNull();
        long totalDatabases = databaseRepository.countByDeletedAtIsNull();

        HostOverviewResponse overview = new HostOverviewResponse(
                liveSample.cpuPercent(),
                liveSample.ramPercent(),
                liveSample.ramUsedGb(),
                liveSample.ramTotalGb(),
                totalUsers,
                totalDatabases,
                liveSample.timestamp()
        );

        HostChartResponse chart = buildChartData(periodHours, liveSample);
        List<TopDatabaseResponse> topDatabases = fetchTopDatabases(sortBy, idTypeDB);

        return new SystemMonitoringResponse(overview, chart, topDatabases);
    }

    @Override
    public DatabaseResourcesResponse getDatabaseResources(
            String currentUsername,
            Integer databaseId,
            int hours,
            boolean refresh
    ) {
        User user = userRepository.findByUsername(currentUsername)
                .orElseThrow(() -> new BusinessException(
                        "Không tìm thấy người dùng: " + currentUsername,
                        HttpStatus.NOT_FOUND
                ));

        Database db = databaseRepository.findByIdAndDeletedAtIsNull(databaseId)
                .orElseThrow(() -> new BusinessException(
                        "Không tìm thấy database id=" + databaseId,
                        HttpStatus.NOT_FOUND
                ));

        boolean isOwner = db.getIdUser().equals(user.getId());
        boolean isAdmin = user.getRole() == Role.ADMIN;
        if (!isOwner && !isAdmin) {
            throw new BusinessException(
                    "Bạn không có quyền xem tài nguyên database này",
                    HttpStatus.FORBIDDEN
            );
        }

        int safeHours = (hours == 6 || hours == 12 || hours == 24) ? hours : 24;
        LocalDateTime now = LocalDateTime.now(VN_ZONE);

        ResourcesHistory latest = resourcesHistoryRepository
                .findTopByIdDBOrderByCreatedAtDesc(db.getId())
                .orElse(null);

        boolean isRunning = db.getStatus() == DatabaseStatus.RUNNING
                && db.getContainerId() != null
                && !db.getContainerId().isBlank();

        boolean needLiveSample = isRunning && (
                refresh
                        || latest == null
                        || latest.getCreatedAt().isBefore(now.minusMinutes(containerStaleMinutes))
        );

        if (needLiveSample) {
            try {
                ContainerUsage usage = fetchContainerStats(db);
                if (usage != null) {
                    latest = resourcesHistoryRepository.save(ResourcesHistory.builder()
                            .idDB(db.getId())
                            .cpuUsage(usage.cpuPercent())
                            .ramUsage(usage.ramPercent())
                            .createdAt(now)
                            .build());
                }
            } catch (Exception e) {
                log.warn("Không thể đọc stats container {} (dbId={}): {}", db.getContainerId(), db.getId(), e.getMessage());
            }

            // Khi bấm Làm mới hoặc DB chưa đo dung lượng lần nào, cập nhật luôn used_storage
            if (refresh || db.getUsedStorage() == null || db.getUsedStorage() == 0f) {
                Float measuredGb = measureContainerStorageGb(db.getContainerId());
                if (measuredGb != null) {
                    db.setUsedStorage(measuredGb);
                    databaseRepository.save(db);
                }
            }
        }

        double cpuLimitCores = db.getCpu() != null ? db.getCpu() : 0.0;
        double ramLimitGb = db.getRam() != null ? db.getRam() : 0.0;
        double storageLimitGb = db.getStorage() != null ? db.getStorage() : 0.0;
        double storageUsedGb = db.getUsedStorage() != null ? db.getUsedStorage() : 0.0;

        double cpuPercent = (isRunning && latest != null) ? clampPercent(latest.getCpuUsage()) : 0.0;
        double ramPercent = (isRunning && latest != null) ? clampPercent(latest.getRamUsage()) : 0.0;
        double storagePercent = storageLimitGb > 0
                ? clampPercent((storageUsedGb / storageLimitGb) * 100.0)
                : 0.0;

        double cpuUsedCores = round2((cpuPercent / 100.0) * cpuLimitCores);
        double ramUsedGb = round2((ramPercent / 100.0) * ramLimitGb);

        LocalDateTime cutoff = now.minusHours(safeHours);
        List<ResourcesHistory> rows = resourcesHistoryRepository
                .findByIdDBAndCreatedAtAfterOrderByCreatedAtAsc(db.getId(), cutoff);

        int step = Math.max(1, (int) Math.ceil(rows.size() / 16.0));
        List<DatabaseResourcesResponse.ResourceHistoryPoint> history = new ArrayList<>();
        for (int i = 0; i < rows.size(); i += step) {
            ResourcesHistory r = rows.get(i);
            history.add(new DatabaseResourcesResponse.ResourceHistoryPoint(
                    r.getCreatedAt().format(LABEL_FMT),
                    r.getCreatedAt(),
                    round1(clampPercent(r.getCpuUsage())),
                    round1(clampPercent(r.getRamUsage()))
            ));
        }

        if (!rows.isEmpty()) {
            ResourcesHistory lastRow = rows.get(rows.size() - 1);
            if (history.isEmpty() || !history.get(history.size() - 1).timestamp().equals(lastRow.getCreatedAt())) {
                history.add(new DatabaseResourcesResponse.ResourceHistoryPoint(
                        lastRow.getCreatedAt().format(LABEL_FMT),
                        lastRow.getCreatedAt(),
                        round1(clampPercent(lastRow.getCpuUsage())),
                        round1(clampPercent(lastRow.getRamUsage()))
                ));
            }
        }

        return new DatabaseResourcesResponse(
                db.getId(),
                db.getStatus().name(),
                round2(cpuLimitCores),
                round1(cpuPercent),
                cpuUsedCores,
                round2(ramLimitGb),
                round1(ramPercent),
                ramUsedGb,
                round2(storageLimitGb),
                round4(storageUsedGb),
                round1(storagePercent),
                latest != null ? latest.getCreatedAt() : null,
                history
        );
    }

    @Override
    public void recordHostMetricsSnapshot() {
        HostSample sample = readCurrentHostMetrics();
        hostHistory.addLast(sample);
        while (hostHistory.size() > hostMaxPoints) {
            hostHistory.pollFirst();
        }
    }

    @Override
    @Transactional
    public void collectAllContainerMetrics() {
        if (!collectingContainers.compareAndSet(false, true)) {
            return;
        }
        try {
            List<Database> runningDbs = databaseRepository.findByStatusAndDeletedAtIsNull(DatabaseStatus.RUNNING);
            if (runningDbs.isEmpty()) {
                return;
            }

            LocalDateTime now = LocalDateTime.now(VN_ZONE);
            List<ResourcesHistory> batch = new ArrayList<>();

            for (Database db : runningDbs) {
                if (db.getContainerId() == null || db.getContainerId().isBlank()) {
                    continue;
                }
                try {
                    ContainerUsage usage = fetchContainerStats(db);
                    if (usage != null) {
                        batch.add(ResourcesHistory.builder()
                                .idDB(db.getId())
                                .cpuUsage(usage.cpuPercent())
                                .ramUsage(usage.ramPercent())
                                .createdAt(now)
                                .build());
                    }
                } catch (Exception e) {
                    log.warn("Không thể đọc stats container {} (dbId={}): {}", db.getContainerId(), db.getId(), e.getMessage());
                }
            }

            if (!batch.isEmpty()) {
                resourcesHistoryRepository.saveAll(batch);
                log.info("Đã lưu {} bản ghi resources_history", batch.size());
            }

            resourcesHistoryRepository.deleteByCreatedAtBefore(now.minusDays(historyRetentionDays));
        } finally {
            collectingContainers.set(false);
        }
    }

    @Override
    @Transactional
    public void collectAllContainerStorage() {
        if (!collectingStorage.compareAndSet(false, true)) {
            return;
        }
        try {
            // Container STOPPED không phát sinh dữ liệu mới nên giữ nguyên used_storage gần nhất
            List<Database> runningDbs = databaseRepository.findByStatusAndDeletedAtIsNull(DatabaseStatus.RUNNING);
            if (runningDbs.isEmpty()) {
                return;
            }

            List<Database> updatedDbs = new ArrayList<>();
            for (Database db : runningDbs) {
                if (db.getContainerId() == null || db.getContainerId().isBlank()) {
                    continue;
                }
                Float measuredGb = measureContainerStorageGb(db.getContainerId());
                if (measuredGb != null) {
                    db.setUsedStorage(measuredGb);
                    updatedDbs.add(db);
                }
            }

            if (!updatedDbs.isEmpty()) {
                databaseRepository.saveAll(updatedDbs);
                log.info("Đã cập nhật dung lượng used_storage cho {} database", updatedDbs.size());
            }
        } finally {
            collectingStorage.set(false);
        }
    }

    // ==================== CONTAINER STORAGE (NAMED VOLUMES) ====================

    private Float measureContainerStorageGb(String containerId) {
        try {
            InspectContainerResponse inspect = dockerClient.inspectContainerCmd(containerId).exec();
            if (inspect.getMounts() == null || inspect.getMounts().isEmpty()) {
                return null;
            }

            Set<String> mountPaths = new LinkedHashSet<>();
            for (InspectContainerResponse.Mount mount : inspect.getMounts()) {
                // Chỉ đo các Docker Named Volume chứa dữ liệu DB
                if (mount.getName() != null && !mount.getName().isBlank()
                        && mount.getDestination() != null
                        && mount.getDestination().getPath() != null
                        && !mount.getDestination().getPath().isBlank()) {
                    mountPaths.add(mount.getDestination().getPath());
                }
            }

            if (mountPaths.isEmpty()) {
                return null;
            }

            long totalKb = 0L;
            boolean measuredAny = false;
            for (String path : mountPaths) {
                Long kb = runDuKilobytes(containerId, path);
                if (kb != null) {
                    totalKb += kb;
                    measuredAny = true;
                }
            }

            if (!measuredAny) {
                return null;
            }
            return (float) round4(totalKb / KB_PER_GB);
        } catch (Exception e) {
            log.warn("Không thể đo dung lượng container {}: {}", containerId, e.getMessage());
            return null;
        }
    }

    private Long runDuKilobytes(String containerId, String path) throws InterruptedException {
        ExecCreateCmdResponse exec = dockerClient.execCreateCmd(containerId)
                .withAttachStdout(true)
                .withAttachStderr(false)
                .withCmd("du", "-sk", path)
                .exec();

        StringBuilder stdout = new StringBuilder();
        boolean completed = dockerClient.execStartCmd(exec.getId())
                .exec(new ResultCallback.Adapter<Frame>() {
                    @Override
                    public void onNext(Frame frame) {
                        if (frame.getStreamType() == StreamType.STDOUT && frame.getPayload() != null) {
                            stdout.append(new String(frame.getPayload(), StandardCharsets.UTF_8));
                        }
                    }
                })
                .awaitCompletion(dockerStorageTimeoutSeconds, TimeUnit.SECONDS);

        if (!completed) {
            log.warn("Timeout khi chạy du -sk {} trên container {}", path, containerId);
            return null;
        }

        // Kết quả dạng: "49152\t/var/lib/mysql"
        String output = stdout.toString().trim();
        if (output.isEmpty()) {
            return null;
        }
        String firstToken = output.split("\\s+")[0];
        try {
            return Long.parseLong(firstToken);
        } catch (NumberFormatException e) {
            log.warn("Không parse được dung lượng từ output '{}' trên container {}", output, containerId);
            return null;
        }
    }

    // ==================== HOST METRICS ====================

    private HostSample readCurrentHostMetrics() {
        LocalDateTime now = LocalDateTime.now(VN_ZONE);
        try {
            OperatingSystemMXBean osBean =
                    (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();

            double rawCpu = osBean.getCpuLoad();
            double cpuPercent = rawCpu >= 0 ? clampPercent(rawCpu * 100.0) : lastKnownCpu();

            long totalBytes = osBean.getTotalMemorySize();
            long freeBytes = osBean.getFreeMemorySize();
            long usedBytes = Math.max(0L, totalBytes - freeBytes);

            double totalGb = round2(totalBytes / BYTES_PER_GB);
            double usedGb = round2(usedBytes / BYTES_PER_GB);
            double ramPercent = totalBytes > 0 ? clampPercent((usedBytes * 100.0) / totalBytes) : 0.0;

            return new HostSample(now, round1(cpuPercent), round1(ramPercent), usedGb, totalGb);
        } catch (Exception e) {
            log.warn("Lỗi đọc tài nguyên máy chủ: {}", e.getMessage());
            return new HostSample(now, 0.0, 0.0, 0.0, 0.0);
        }
    }

    private double lastKnownCpu() {
        HostSample last = hostHistory.peekLast();
        return last != null ? last.cpuPercent() : 0.0;
    }

    private void appendOrReplaceRecentHostSample(HostSample sample) {
        HostSample last = hostHistory.peekLast();
        if (last != null && last.timestamp().plusMinutes(1).isAfter(sample.timestamp())) {
            hostHistory.pollLast();
        }
        hostHistory.addLast(sample);
        while (hostHistory.size() > hostMaxPoints) {
            hostHistory.pollFirst();
        }
    }

    private HostChartResponse buildChartData(int periodHours, HostSample liveSample) {
        int safePeriod = (periodHours == 6 || periodHours == 24) ? periodHours : 1;
        LocalDateTime cutoff = LocalDateTime.now(VN_ZONE).minusHours(safePeriod);

        List<HostSample> filtered = hostHistory.stream()
                .filter(s -> !s.timestamp().isBefore(cutoff))
                .toList();

        if (filtered.isEmpty()) {
            filtered = List.of(liveSample);
        }

        int step = Math.max(1, (int) Math.ceil(filtered.size() / 12.0));
        List<String> labels = new ArrayList<>();
        List<Double> cpu = new ArrayList<>();
        List<Double> ram = new ArrayList<>();

        for (int i = 0; i < filtered.size(); i += step) {
            HostSample point = filtered.get(i);
            labels.add(point.timestamp().format(LABEL_FMT));
            cpu.add(point.cpuPercent());
            ram.add(point.ramPercent());
        }

        HostSample latest = filtered.get(filtered.size() - 1);
        String latestLabel = latest.timestamp().format(LABEL_FMT);
        if (labels.isEmpty() || !labels.get(labels.size() - 1).equals(latestLabel)) {
            labels.add(latestLabel);
            cpu.add(latest.cpuPercent());
            ram.add(latest.ramPercent());
        }

        return new HostChartResponse(labels, cpu, ram);
    }

    // ==================== TOP DATABASES & DOCKER STATS ====================

    private List<TopDatabaseResponse> fetchTopDatabases(String sortBy, Integer idTypeDB) {
        String dbSortBy = switch (sortBy == null ? "cpu" : sortBy.toLowerCase()) {
            case "ram", "ramusage" -> "ramUsage";
            case "storage", "storageusage" -> "storageUsage";
            default -> "cpuUsage";
        };

        Page<AdminDatabaseProjection> page = databaseRepository.findAllForAdmin(
                null,
                null,
                idTypeDB,
                dbSortBy,
                "desc",
                PageRequest.of(0, 5)
        );

        return page.getContent().stream().map(p -> {
            boolean isRunning = "RUNNING".equalsIgnoreCase(p.getStatus());
            double cpuLimit = p.getCpuLimit() != null ? p.getCpuLimit() : 0.0;
            double ramLimitGb = p.getRamLimit() != null ? p.getRamLimit() : 0.0;
            double ramLimitMb = ramLimitGb * 1024.0;
            double storageLimitGb = p.getStorageLimit() != null ? p.getStorageLimit() : 0.0;
            double usedStorageGb = p.getUsedStorage() != null ? p.getUsedStorage() : 0.0;

            double cpuPercent = isRunning && p.getCpuUsage() != null ? clampPercent(p.getCpuUsage()) : 0.0;
            double ramPercent = isRunning && p.getRamUsage() != null ? clampPercent(p.getRamUsage()) : 0.0;
            double storagePercent = storageLimitGb > 0
                    ? clampPercent((usedStorageGb / storageLimitGb) * 100.0)
                    : 0.0;

            double cpuUsedCores = round2((cpuPercent / 100.0) * cpuLimit);
            double ramUsedMb = round1((ramPercent / 100.0) * ramLimitMb);

            String ownerName = (p.getOwnerFullname() != null && !p.getOwnerFullname().isBlank())
                    ? p.getOwnerFullname()
                    : p.getOwnerUsername();

            return new TopDatabaseResponse(
                    p.getId(),
                    p.getName(),
                    p.getIdTypeDB(),
                    p.getEngineName(),
                    ownerName,
                    p.getStatus(),
                    round1(cpuPercent),
                    cpuUsedCores,
                    round2(cpuLimit),
                    round1(ramPercent),
                    ramUsedMb,
                    round1(ramLimitMb),
                    round1(storagePercent),
                    round4(usedStorageGb),
                    round2(storageLimitGb)
            );
        }).toList();
    }

    private record ContainerUsage(float cpuPercent, float ramPercent) {}

    private ContainerUsage fetchContainerStats(Database db) throws Exception {
        CompletableFuture<Statistics> future = new CompletableFuture<>();
        dockerClient.statsCmd(db.getContainerId())
                .withNoStream(true)
                .exec(new ResultCallback.Adapter<Statistics>() {
                    @Override
                    public void onNext(Statistics stats) {
                        future.complete(stats);
                        try {
                            close();
                        } catch (IOException ignored) {
                        }
                    }

                    @Override
                    public void onError(Throwable throwable) {
                        future.completeExceptionally(throwable);
                    }
                });

        Statistics stats = future.get(dockerStatsTimeoutSeconds, TimeUnit.SECONDS);
        if (stats == null) {
            return null;
        }

        double cpuPercent = calculateContainerCpuPercent(stats, db.getCpu());
        double ramPercent = calculateContainerRamPercent(stats, db.getRam());
        return new ContainerUsage((float) round2(cpuPercent), (float) round2(ramPercent));
    }

    private double calculateContainerCpuPercent(Statistics stats, Float cpuLimitCores) {
        CpuStatsConfig cpuStats = stats.getCpuStats();
        CpuStatsConfig preCpuStats = stats.getPreCpuStats();
        if (cpuStats == null || preCpuStats == null
                || cpuStats.getCpuUsage() == null || preCpuStats.getCpuUsage() == null) {
            return 0.0;
        }

        Long totalUsage = cpuStats.getCpuUsage().getTotalUsage();
        Long preTotalUsage = preCpuStats.getCpuUsage().getTotalUsage();
        Long systemUsage = cpuStats.getSystemCpuUsage();
        Long preSystemUsage = preCpuStats.getSystemCpuUsage();
        if (totalUsage == null || preTotalUsage == null || systemUsage == null || preSystemUsage == null) {
            return 0.0;
        }

        long cpuDelta = totalUsage - preTotalUsage;
        long systemDelta = systemUsage - preSystemUsage;
        if (cpuDelta <= 0 || systemDelta <= 0) {
            return 0.0;
        }

        long onlineCpus = cpuStats.getOnlineCpus() != null && cpuStats.getOnlineCpus() > 0
                ? cpuStats.getOnlineCpus()
                : Runtime.getRuntime().availableProcessors();

        double coresUsed = ((double) cpuDelta / (double) systemDelta) * onlineCpus;
        if (cpuLimitCores != null && cpuLimitCores > 0f) {
            return clampPercent((coresUsed / cpuLimitCores) * 100.0);
        }
        return clampPercent(coresUsed * 100.0);
    }

    private double calculateContainerRamPercent(Statistics stats, Float ramLimitGb) {
        MemoryStatsConfig mem = stats.getMemoryStats();
        if (mem == null || mem.getUsage() == null) {
            return 0.0;
        }

        long usageBytes = mem.getUsage();
        long limitBytes = (mem.getLimit() != null && mem.getLimit() > 0)
                ? mem.getLimit()
                : (ramLimitGb != null && ramLimitGb > 0 ? Math.round(ramLimitGb * BYTES_PER_GB) : 0L);

        if (limitBytes <= 0) {
            return 0.0;
        }
        return clampPercent((usageBytes * 100.0) / limitBytes);
    }

    private double clampPercent(double val) {
        if (Double.isNaN(val) || Double.isInfinite(val)) return 0.0;
        return Math.max(0.0, Math.min(100.0, val));
    }

    private double round1(double val) {
        return Math.round(val * 10.0) / 10.0;
    }

    private double round2(double val) {
        return Math.round(val * 100.0) / 100.0;
    }

    private double round4(double val) {
        return Math.round(val * 10000.0) / 10000.0;
    }
}
