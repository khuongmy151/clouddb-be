package com.example.clouddbbe.module.dashboard.service;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.module.activity.dto.ActivityLogResponse;
import com.example.clouddbbe.module.activity.entity.ActivityLog;
import com.example.clouddbbe.module.activity.repository.ActivityLogRepository;
import com.example.clouddbbe.module.dashboard.dto.DashboardResponse;
import com.example.clouddbbe.module.database.dto.DatabaseResponse;
import com.example.clouddbbe.module.database.service.DatabaseService;
import com.example.clouddbbe.module.notification.dto.NotificationResponse;
import com.example.clouddbbe.module.notification.service.NotificationService;
import com.example.clouddbbe.module.user.entity.User;
import com.example.clouddbbe.module.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

@Service
@RequiredArgsConstructor
public class DashboardServiceImpl implements DashboardService {

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final int RECENT_DB_LIMIT = 5;
    private static final int RECENT_NOTIFICATION_LIMIT = 4;
    private static final int RECENT_ACTIVITY_LIMIT = 5;

    private final UserRepository userRepository;
    private final DatabaseService databaseService;
    private final NotificationService notificationService;
    private final ActivityLogRepository activityLogRepository;

    @Override
    public DashboardResponse getDashboard(String username) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new BusinessException(
                        "Không tìm thấy người dùng: " + username,
                        HttpStatus.NOT_FOUND
                ));

        // 1. Cơ sở dữ liệu của user (tổng số, đang hoạt động, 5 DB gần nhất)
        List<DatabaseResponse> allMyDatabases = databaseService.getMyDatabases(username);
        int totalDatabases = allMyDatabases.size();
        long runningDatabases = allMyDatabases.stream()
                .filter(db -> db.status() != null && "RUNNING".equalsIgnoreCase(db.status().toString()))
                .count();
        List<DatabaseResponse> recentDatabases = allMyDatabases.stream()
                .limit(RECENT_DB_LIMIT)
                .toList();

        // 2. 4 thông báo mới nhất + số thông báo chưa đọc
        List<NotificationResponse> recentNotifications = notificationService
                .getNotifications(user.getId(), PageRequest.of(0, RECENT_NOTIFICATION_LIMIT))
                .getContent();
        long unreadNotifications = notificationService.countUnread(user.getId());

        // 3. 5 hoạt động gần đây nhất của user (sắp xếp mới nhất lên đầu)
        Page<ActivityLog> activityPage = activityLogRepository.searchMyLogs(
                user.getId(),
                null,
                null,
                null,
                PageRequest.of(0, RECENT_ACTIVITY_LIMIT, Sort.by(Sort.Direction.DESC, "createdAt"))
        );

        List<ActivityLogResponse> recentActivities = activityPage.getContent().stream()
                .map(log -> ActivityLogResponse.builder()
                        .id(log.getId())
                        .idUser(log.getIdUser())
                        .targetUser(log.getTargetUser())
                        .targetDb(log.getTargetDb())
                        .actionType(log.getActionType())
                        .description(log.getDescription())
                        .createdAt(log.getCreatedAt())
                        .username(user.getUsername())
                        .fullname(user.getFullname())
                        .build())
                .toList();

        String displayName = (user.getFullname() != null && !user.getFullname().isBlank())
                ? user.getFullname()
                : user.getUsername();

        return new DashboardResponse(
                user.getUsername(),
                displayName,
                user.getRole().name(),
                LocalDateTime.now(VN_ZONE),
                totalDatabases,
                runningDatabases,
                unreadNotifications,
                recentDatabases,
                recentNotifications,
                recentActivities
        );
    }
}
