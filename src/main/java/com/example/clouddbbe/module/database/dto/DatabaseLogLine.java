package com.example.clouddbbe.module.database.dto;

public record DatabaseLogLine(
        String timestamp,
        String level,   // INFO | WARN | ERROR | RAW
        String stream,  // STDOUT | STDERR
        String message
) {}