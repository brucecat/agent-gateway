package io.agentgateway.consumer.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.consumer.config.ConsumerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Minimal ClickHouse HTTP interface client built on {@link java.net.http.HttpClient}
 * (no JDBC driver). Inserts send {@code INSERT ... FORMAT JSONEachRow} as the
 * {@code query} parameter with row data in the request body; selects send the
 * SQL in the body and bound values as {@code param_<name>} query parameters so
 * no user-controlled value is concatenated into the SQL text.
 *
 * <p>Every non-2xx response and every transport failure is logged and thrown as
 * {@link AnalyticsStoreException}; failures are never swallowed.</p>
 */
public class ClickHouseClient {

    private static final Logger log = LoggerFactory.getLogger(ClickHouseClient.class);
    private static final int MAX_ERROR_BODY_LENGTH = 500;

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String database;
    private final String username;
    private final String password;
    private final Duration requestTimeout;

    public ClickHouseClient(ConsumerProperties.ClickHouse properties, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.baseUrl = trimTrailingSlashes(properties.getUrl());
        this.database = properties.getDatabase();
        this.username = properties.getUsername();
        this.password = properties.getPassword();
        this.requestTimeout = properties.getRequestTimeout();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * Inserts rows into {@code table} using {@code FORMAT JSONEachRow}. Field
     * names come from the row map keys, values are JSON-encoded by Jackson, so
     * quotes, backslashes and newlines inside string fields (e.g. audit
     * {@code detail}) are escaped correctly.
     */
    public void insertRows(String table, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return;
        }
        StringBuilder body = new StringBuilder();
        for (Map<String, Object> row : rows) {
            try {
                body.append(objectMapper.writeValueAsString(row)).append('\n');
            } catch (JsonProcessingException failure) {
                throw new AnalyticsStoreException("Failed to serialize ClickHouse row for " + table, failure);
            }
        }
        String columns = String.join(", ", rows.get(0).keySet());
        String sql = "INSERT INTO " + table + " (" + columns + ") FORMAT JSONEachRow";
        send(sql, body.toString(), Map.of(), "insert into " + table);
    }

    /**
     * Runs a SELECT whose SQL already ends with {@code FORMAT JSONEachRow}.
     *
     * @param parameters values bound through ClickHouse HTTP query parameters
     *                   ({@code {name:Type}} in SQL), sent as {@code param_<name>}
     * @return raw response body (one JSON object per line)
     */
    public String select(String sql, Map<String, String> parameters, String description) {
        return send(null, sql, parameters, description);
    }

    private String send(String sqlParam, String body, Map<String, String> parameters, String description) {
        URI uri = buildUri(sqlParam, parameters);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
                .header("Content-Type", "text/plain; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
        if (username != null && !username.isBlank()) {
            builder.header("X-ClickHouse-User", username);
        }
        if (password != null && !password.isEmpty()) {
            builder.header("X-ClickHouse-Key", password);
        }
        try {
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String detail = truncate(response.body());
                log.error("ClickHouse {} failed with HTTP {}: {}", description, response.statusCode(), detail);
                throw new AnalyticsStoreException("ClickHouse " + description + " failed with HTTP "
                        + response.statusCode() + ": " + detail);
            }
            return response.body();
        } catch (IOException failure) {
            log.error("ClickHouse {} failed: {}", description, failure.toString());
            throw new AnalyticsStoreException("ClickHouse " + description + " failed: " + failure.getMessage(), failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.error("ClickHouse {} was interrupted", description);
            throw new AnalyticsStoreException("ClickHouse " + description + " was interrupted", interrupted);
        }
    }

    private URI buildUri(String sqlParam, Map<String, String> parameters) {
        StringBuilder uri = new StringBuilder(baseUrl).append("/?database=").append(encode(database))
                .append("&session_timezone=UTC");
        if (sqlParam != null) {
            uri.append("&query=").append(encode(sqlParam));
        }
        for (Map.Entry<String, String> parameter : parameters.entrySet()) {
            uri.append("&param_").append(encode(parameter.getKey())).append('=').append(encode(parameter.getValue()));
        }
        return URI.create(uri.toString());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String trimTrailingSlashes(String url) {
        String result = url == null ? "" : url.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String truncate(String body) {
        if (body == null) {
            return "";
        }
        String singleLine = body.strip();
        return singleLine.length() <= MAX_ERROR_BODY_LENGTH
                ? singleLine
                : singleLine.substring(0, MAX_ERROR_BODY_LENGTH) + "...";
    }
}
