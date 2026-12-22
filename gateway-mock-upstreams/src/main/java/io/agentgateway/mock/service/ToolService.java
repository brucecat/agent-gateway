package io.agentgateway.mock.service;

import io.agentgateway.mock.support.MockIds;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class ToolService {

    private static final Set<String> SUPPORTED_TOOLS = Set.of(
            "search_knowledge",
            "get_weather",
            "send_email",
            "delete_account");

    public boolean supports(String toolName) {
        return SUPPORTED_TOOLS.contains(toolName);
    }

    public Optional<Map<String, Object>> execute(String toolName, Map<String, Object> arguments) {
        if (!supports(toolName)) {
            return Optional.empty();
        }
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        return switch (toolName) {
            case "search_knowledge" -> Optional.of(searchKnowledge(args));
            case "get_weather" -> Optional.of(getWeather(args));
            case "send_email" -> Optional.of(sendEmail(args));
            case "delete_account" -> Optional.of(deleteAccount(args));
            default -> Optional.empty();
        };
    }

    private Map<String, Object> searchKnowledge(Map<String, Object> arguments) {
        String query = textArg(arguments, "query", "q", "input");
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("title", "Mock knowledge result");
        hit.put("snippet", query.isBlank()
                ? "Simulated knowledge-base snippet."
                : "Simulated knowledge-base snippet for: " + query);
        hit.put("score", 0.93);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", query);
        result.put("top_k", arguments.getOrDefault("top_k", 3));
        result.put("results", List.of(hit));
        result.put("count", 1);
        return result;
    }

    private Map<String, Object> getWeather(Map<String, Object> arguments) {
        String location = textArg(arguments, "location", "city", "place");
        if (location.isBlank()) {
            location = "unknown";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("location", location);
        result.put("temperature_c", 22);
        result.put("condition", "partly_cloudy");
        result.put("humidity_percent", 55);
        result.put("forecast", List.of("Today: partly cloudy", "Tomorrow: light rain"));
        return result;
    }

    private Map<String, Object> sendEmail(Map<String, Object> arguments) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("to", valueOrDefault(textArg(arguments, "to", "recipient"), "unknown@example.com"));
        result.put("subject", valueOrDefault(textArg(arguments, "subject"), "(no subject)"));
        result.put("status", "sent");
        result.put("message_id", MockIds.newId("mail_"));
        return result;
    }

    private Map<String, Object> deleteAccount(Map<String, Object> arguments) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("account_id", valueOrDefault(textArg(arguments, "account_id", "accountId", "id"), "unknown"));
        result.put("status", "deleted");
        return result;
    }

    private String textArg(Map<String, Object> arguments, String... keys) {
        for (String key : keys) {
            Object value = arguments.get(key);
            if (value != null && !value.toString().isBlank()) {
                return value.toString();
            }
        }
        return "";
    }

    private String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
