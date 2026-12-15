package com.example.clouddbbe.module.monitoring.dto;

import java.util.List;

public record HostChartResponse(
        List<String> labels,
        List<Double> cpu,
        List<Double> ram
) {}