package vn.rikkei.libra.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.rikkei.libra.common.BusinessException;

@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final long MAX_RETRY_AFTER_MS = 3_000L;
    private static final long DEFAULT_RETRY_AFTER_MS = 500L;

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public LlmClient(LlmProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.timeout())
                .build();
    }

    /**
     * Gọi API Chat Completions kiểu OpenAI và trả về nội dung ở choices[0].message.content.
     * Nếu HTTP 429: chờ theo Retry-After (tối đa 3 giây) rồi thử lại 1 lần.
     * Nếu lỗi HTTP (4xx/5xx), lỗi kết nối hoặc quá thời gian: ném 503 AI_UNAVAILABLE.
     */
    public String chatCompletion(String systemPrompt, String userPrompt) {
        HttpRequest request = buildRequest(systemPrompt, userPrompt);

        HttpResponse<String> response = sendOnce(request);
        if (response.statusCode() == 429) {
            long waitMs = parseRetryAfterMillis(response.headers().firstValue("Retry-After").orElse(null));
            log.warn("LLM trả HTTP 429, chờ {}ms rồi thử lại 1 lần", waitMs);
            sleepBeforeRetry(waitMs);
            response = sendOnce(request);
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            log.warn("LLM trả mã HTTP lỗi: {}", status);
            throw new BusinessException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE",
                    "Dịch vụ AI tạm thời không khả dụng (mã phản hồi " + status + ")"
            );
        }

        return extractMessageContent(response.body());
    }

    private HttpRequest buildRequest(String systemPrompt, String userPrompt) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", properties.getModel());
            body.put("response_format", Map.of("type", "json_object"));
            body.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt)
            ));
            String json = objectMapper.writeValueAsString(body);

            String apiKey = properties.getApiKey() == null ? "" : properties.getApiKey();
            return HttpRequest.newBuilder()
                    .uri(URI.create(properties.chatCompletionsUrl()))
                    .timeout(properties.timeout())
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException | IOException ex) {
            log.warn("Không thể tạo request gọi LLM: {}", ex.getClass().getSimpleName());
            throw new BusinessException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE",
                    "Cấu hình kết nối tới dịch vụ AI không hợp lệ"
            );
        }
    }

    private HttpResponse<String> sendOnce(HttpRequest request) {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException ex) {
            log.warn("Gọi LLM quá thời gian chờ ({}s)", properties.getTimeoutSeconds());
            throw new BusinessException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE",
                    "Dịch vụ AI phản hồi quá thời gian chờ"
            );
        } catch (IOException ex) {
            log.warn("Lỗi kết nối tới dịch vụ LLM: {}", ex.getClass().getSimpleName());
            throw new BusinessException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE",
                    "Không thể kết nối tới dịch vụ AI"
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE",
                    "Yêu cầu tới dịch vụ AI bị gián đoạn"
            );
        }
    }

    private void sleepBeforeRetry(long waitMs) {
        if (waitMs <= 0) {
            return;
        }
        try {
            Thread.sleep(waitMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_UNAVAILABLE",
                    "Yêu cầu tới dịch vụ AI bị gián đoạn khi chờ thử lại"
            );
        }
    }

    static long parseRetryAfterMillis(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return DEFAULT_RETRY_AFTER_MS;
        }
        String trimmed = headerValue.trim();
        try {
            double seconds = Double.parseDouble(trimmed);
            if (!Double.isFinite(seconds) || seconds <= 0) {
                return 0L;
            }
            return Math.min(MAX_RETRY_AFTER_MS, Math.round(seconds * 1000.0));
        } catch (NumberFormatException ignored) {
            // Thử định dạng HTTP-date (RFC 1123)
        }
        try {
            ZonedDateTime target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
            long diffMs = Duration.between(Instant.now(), target.toInstant()).toMillis();
            return Math.max(0L, Math.min(MAX_RETRY_AFTER_MS, diffMs));
        } catch (DateTimeParseException ignored) {
            return DEFAULT_RETRY_AFTER_MS;
        }
    }

    private String extractMessageContent(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                return null;
            }
            JsonNode content = choices.get(0).path("message").path("content");
            return content.isTextual() ? content.asText() : null;
        } catch (IOException ex) {
            return null;
        }
    }
}
