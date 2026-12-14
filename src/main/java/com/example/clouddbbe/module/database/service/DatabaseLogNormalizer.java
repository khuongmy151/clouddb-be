package com.example.clouddbbe.module.database.service;

import com.example.clouddbbe.module.database.dto.DatabaseLogLine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class DatabaseLogNormalizer {

    private static final DateTimeFormatter DISPLAY_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private static final Pattern ANSI_PATTERN = Pattern.compile("\\u001B\\[[;\\d]*[ -/]*[@-~]");

    private static final Pattern ISO_PREFIX_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?)\\s+(.*)$"
    );

    private static final Pattern STANDARD_PREFIX_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:\\s+[A-Z]{2,5})?)\\s+(.*)$"
    );

    private static final int MAX_MONGO_ATTR_LENGTH = 240;

    private final ObjectMapper objectMapper = new ObjectMapper();

    public DatabaseLogLine normalize(String engineName, String rawLine, String stream) {
        String cleaned = cleanLine(rawLine);
        if (cleaned.isEmpty()) {
            return null;
        }

        String normalizedEngine = engineName == null
                ? ""
                : engineName.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");

        if (normalizedEngine.contains("mongo")) {
            return parseMongoLine(cleaned, stream);
        }
        if (normalizedEngine.contains("mysql")) {
            return parseMysqlLine(cleaned, stream);
        }
        if (normalizedEngine.contains("postgre")) {
            return parsePostgresLine(cleaned, stream);
        }
        if (normalizedEngine.contains("sqlserver") || normalizedEngine.contains("mssql")) {
            return parseSqlServerLine(cleaned, stream);
        }
        return parseGenericLine(cleaned, stream);
    }

    public String formatForDownload(DatabaseLogLine line) {
        StringBuilder sb = new StringBuilder();
        if (line.timestamp() != null && !line.timestamp().isBlank()) {
            sb.append('[').append(line.timestamp()).append("] ");
        }
        sb.append('[').append(line.level()).append("] ");
        sb.append(line.message());
        return sb.toString();
    }

    private DatabaseLogLine parseMongoLine(String line, String stream) {
        if (line.startsWith("{") && line.endsWith("}")) {
            try {
                JsonNode root = objectMapper.readTree(line);
                String rawDate = root.path("t").path("$date").asText(null);
                String timestamp = formatTimestampIfIso(rawDate);

                String severity = root.path("s").asText("").toUpperCase(Locale.ROOT);
                String level = switch (severity) {
                    case "E", "F" -> "ERROR";
                    case "W" -> "WARN";
                    case "I", "D1", "D2", "D3", "D4", "D5" -> "INFO";
                    default -> "RAW";
                };

                String component = root.path("c").asText("");
                String msg = root.path("msg").asText("");
                JsonNode attrNode = root.get("attr");

                StringBuilder formatted = new StringBuilder();
                if (!component.isBlank()) {
                    formatted.append('[').append(component).append("] ");
                }
                formatted.append(msg.isBlank() ? line : msg);

                if (attrNode != null && !attrNode.isNull() && !attrNode.isEmpty()) {
                    String attrStr = attrNode.toString();
                    if (attrStr.length() > MAX_MONGO_ATTR_LENGTH) {
                        attrStr = attrStr.substring(0, MAX_MONGO_ATTR_LENGTH) + "...";
                    }
                    formatted.append(" | ").append(attrStr);
                }

                return new DatabaseLogLine(timestamp, level, stream, formatted.toString());
            } catch (Exception ignored) {
                // Nếu không phải JSON hợp lệ (ví dụ log entrypoint shell), rơi xuống parse chung
            }
        }
        return parseGenericLine(line, stream);
    }

    private DatabaseLogLine parseMysqlLine(String line, String stream) {
        String timestamp = null;
        String body = line;

        Matcher iso = ISO_PREFIX_PATTERN.matcher(line);
        if (iso.matches()) {
            timestamp = formatTimestampIfIso(iso.group(1));
            body = iso.group(2).trim();
        }

        String lower = body.toLowerCase(Locale.ROOT);
        String level;
        if (lower.contains("[error]") || lower.contains(" error ") || lower.startsWith("error")) {
            level = "ERROR";
        } else if (lower.contains("[warning]") || lower.contains("warning:")) {
            level = "WARN";
        } else if (lower.contains("[system]") || lower.contains("[note]") || lower.contains("[info]")) {
            level = "INFO";
        } else {
            level = "STDERR".equals(stream) ? detectGenericLevel(lower, "INFO") : "INFO";
        }

        return new DatabaseLogLine(timestamp, level, stream, body);
    }

    private DatabaseLogLine parsePostgresLine(String line, String stream) {
        String timestamp = null;
        String body = line;

        Matcher std = STANDARD_PREFIX_PATTERN.matcher(line);
        if (std.matches()) {
            timestamp = trimTimestamp(std.group(1));
            body = std.group(2).trim();
        }

        String upper = body.toUpperCase(Locale.ROOT);
        String level;
        if (upper.contains("FATAL:") || upper.contains("PANIC:") || upper.contains("ERROR:")) {
            level = "ERROR";
        } else if (upper.contains("WARNING:")) {
            level = "WARN";
        } else if (upper.contains("LOG:") || upper.contains("INFO:")
                || upper.contains("DETAIL:") || upper.contains("HINT:")
                || upper.contains("STATEMENT:")) {
            level = "INFO";
        } else {
            level = detectGenericLevel(body.toLowerCase(Locale.ROOT), "INFO");
        }

        return new DatabaseLogLine(timestamp, level, stream, body);
    }

    private DatabaseLogLine parseSqlServerLine(String line, String stream) {
        String timestamp = null;
        String body = line;

        Matcher std = STANDARD_PREFIX_PATTERN.matcher(line);
        if (std.matches()) {
            timestamp = trimTimestamp(std.group(1));
            body = std.group(2).trim();
        }

        String lower = body.toLowerCase(Locale.ROOT);
        String level;
        if (lower.contains("error:") || lower.contains("error ") || lower.contains("failed")
                || lower.contains("fatal") || lower.contains("exception")) {
            level = "ERROR";
        } else if (lower.contains("warning") || lower.contains("warn:")) {
            level = "WARN";
        } else {
            level = "INFO";
        }

        return new DatabaseLogLine(timestamp, level, stream, body);
    }

    private DatabaseLogLine parseGenericLine(String line, String stream) {
        String timestamp = null;
        String body = line;

        Matcher iso = ISO_PREFIX_PATTERN.matcher(line);
        if (iso.matches()) {
            timestamp = formatTimestampIfIso(iso.group(1));
            body = iso.group(2).trim();
        } else {
            Matcher std = STANDARD_PREFIX_PATTERN.matcher(line);
            if (std.matches()) {
                timestamp = trimTimestamp(std.group(1));
                body = std.group(2).trim();
            }
        }

        String level = detectGenericLevel(body.toLowerCase(Locale.ROOT), "RAW");
        return new DatabaseLogLine(timestamp, level, stream, body);
    }

    private String detectGenericLevel(String lowerBody, String fallback) {
        if (lowerBody.contains("error") || lowerBody.contains("fatal")
                || lowerBody.contains("panic") || lowerBody.contains("exception")) {
            return "ERROR";
        }
        if (lowerBody.contains("warn")) {
            return "WARN";
        }
        if (lowerBody.contains("info") || lowerBody.contains("note") || lowerBody.contains("ready")) {
            return "INFO";
        }
        return fallback;
    }

    private String cleanLine(String rawLine) {
        if (rawLine == null) {
            return "";
        }
        String withoutAnsi = ANSI_PATTERN.matcher(rawLine).replaceAll("");
        return withoutAnsi.replace("\r", "").trim();
    }

    private String formatTimestampIfIso(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            Instant instant = OffsetDateTime.parse(raw).toInstant();
            return DISPLAY_TIME_FORMAT.format(instant);
        } catch (Exception ignored) {
            return trimTimestamp(raw);
        }
    }

    private String trimTimestamp(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.length() > 19 ? trimmed.substring(0, 19).replace('T', ' ') : trimmed;
    }
}