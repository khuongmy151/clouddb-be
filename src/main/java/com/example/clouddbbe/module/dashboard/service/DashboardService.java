package com.example.clouddbbe.module.dashboard.service;

import com.example.clouddbbe.module.dashboard.dto.DashboardResponse;

public interface DashboardService {

    DashboardResponse getDashboard(String username);
}
