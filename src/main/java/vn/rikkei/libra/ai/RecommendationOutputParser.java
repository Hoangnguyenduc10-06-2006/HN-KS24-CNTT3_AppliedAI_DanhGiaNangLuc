package vn.rikkei.libra.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class RecommendationOutputParser {

    private static final Pattern MARKDOWN_FENCE_PATTERN =
            Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);

    private final ObjectMapper objectMapper;

    public RecommendationOutputParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public record RawRecommendation(Long bookId, String reason) {
    }

    /**
     * Tách JSON từ đầu ra LLM (hỗ trợ cả JSON thuần, bọc trong khối markdown ```json ... ```,
     * hoặc có chữ thừa trước/sau) và kiểm tra đúng cấu trúc {"recommendations": [...]}.
     */
    public Optional<List<RawRecommendation>> parse(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            return Optional.empty();
        }
        Optional<JsonNode> rootOpt = extractJsonObject(rawContent.trim());
        if (rootOpt.isEmpty()) {
            return Optional.empty();
        }
        JsonNode root = rootOpt.get();
        JsonNode recommendationsNode = root.get("recommendations");
        if (recommendationsNode == null || !recommendationsNode.isArray()) {
            return Optional.empty();
        }

        List<RawRecommendation> parsed = new ArrayList<>();
        for (JsonNode itemNode : recommendationsNode) {
            if (!itemNode.isObject()) {
                continue;
            }
            Long bookId = extractBookId(itemNode.get("bookId"));
            if (bookId == null) {
                continue;
            }
            JsonNode reasonNode = itemNode.get("reason");
            String reason = (reasonNode != null && reasonNode.isTextual())
                    ? reasonNode.asText().trim()
                    : "";
            parsed.add(new RawRecommendation(bookId, reason));
        }
        return Optional.of(parsed);
    }

    private Optional<JsonNode> extractJsonObject(String text) {
        // 1. Thử parse trực tiếp toàn bộ chuỗi
        if (text.startsWith("{")) {
            Optional<JsonNode> direct = tryParseObject(text);
            if (direct.isPresent()) {
                return direct;
            }
        }

        // 2. Thử tách từ khối markdown ```json ... ``` hoặc ``` ... ```
        Matcher matcher = MARKDOWN_FENCE_PATTERN.matcher(text);
        while (matcher.find()) {
            String block = matcher.group(1).trim();
            Optional<JsonNode> fenced = tryParseObject(block);
            if (fenced.isPresent()) {
                return fenced;
            }
        }

        // 3. Quét các khối JSON object cân bằng dấu { ... } khi có chữ thừa trước/sau
        JsonNode fallbackObject = null;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            if (text.charAt(i) != '{') {
                continue;
            }
            int end = findMatchingBrace(text, i);
            if (end < 0) {
                continue;
            }
            Optional<JsonNode> candidate = tryParseObject(text.substring(i, end + 1));
            if (candidate.isPresent()) {
                JsonNode node = candidate.get();
                if (node.has("recommendations")) {
                    return Optional.of(node);
                }
                if (fallbackObject == null) {
                    fallbackObject = node;
                }
            }
        }
        return Optional.ofNullable(fallbackObject);
    }

    private int findMatchingBrace(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private Optional<JsonNode> tryParseObject(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(candidate);
            return node != null && node.isObject() ? Optional.of(node) : Optional.empty();
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    private Long extractBookId(JsonNode idNode) {
        if (idNode == null || idNode.isNull()) {
            return null;
        }
        if (idNode.isIntegralNumber()) {
            return idNode.longValue();
        }
        if (idNode.isTextual()) {
            String raw = idNode.asText().trim();
            if (raw.isEmpty()) {
                return null;
            }
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
