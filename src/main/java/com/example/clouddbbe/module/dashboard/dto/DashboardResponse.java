package com.example.clouddbbe.module.dashboard.dto;

import com.example.clouddbbe.module.activity.dto.ActivityLogResponse;
import com.example.clouddbbe.module.database.dto.DatabaseResponse;
import com.example.clouddbbe.module.notification.dto.NotificationResponse;

import java.time.LocalDateTime;
import java.util.List;

public record DashboardResponse(
        String username,
        String fullname,
        String role,
        LocalDateTime serverTime,
        int totalDatabases,
        long runningDatabases,
        long unreadNotifications,
        List<DatabaseResponse> recentDatabases,
        List<NotificationResponse> recentNotifications,
        List<ActivityLogResponse> recentActivities
) {}
