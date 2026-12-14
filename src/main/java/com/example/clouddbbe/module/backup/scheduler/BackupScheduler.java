package com.example.clouddbbe.module.backup.scheduler;

import com.example.clouddbbe.module.backup.service.BackupService;
import com.example.clouddbbe.module.dbconfig.entity.TypeDatabase;
import com.example.clouddbbe.module.dbconfig.repository.TypeDatabaseRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class BackupScheduler {

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final TypeDatabaseRepository typeDatabaseRepository;
    private final BackupService backupService;

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Ho_Chi_Minh")
    public void checkAndTriggerScheduledBackups() {
        LocalDate today = LocalDate.now(VN_ZONE);
        LocalTime nowMinute = LocalTime.now(VN_ZONE).withSecond(0).withNano(0);

        List<TypeDatabase> types = typeDatabaseRepository.findAll();
        for (TypeDatabase type : types) {
            if (type.getBackupTime() == null) {
                continue;
            }
            LocalTime scheduledMinute = type.getBackupTime().withSecond(0).withNano(0);
            boolean isTimeMatched = scheduledMinute.equals(nowMinute);
            boolean alreadyRanToday = today.equals(type.getLastBackupDate());

            if (isTimeMatched && !alreadyRanToday) {
                type.setLastBackupDate(today);
                typeDatabaseRepository.save(type);

                log.info("Đến giờ sao lưu ({}) cho {} — kích hoạt batch backup", nowMinute, type.getName());
                backupService.runScheduledBatchForType(type.getId());
            }
        }
    }
}