package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.NumenIo;
import com.dwinovo.numen.api.home.Homes;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * 主人客户端上的研究服务：从 {@code config/numen/client/search.json} 读 provider 配置，从
 * {@code config/numen/client/keys/} 读密钥（不进入服务端配置、存档、日志或消息），有界执行
 * “搜索—阅读—再搜索”。只启用已实现并可验证的 provider 适配器（Tavily / Bocha / Google CSE）；
 * 未配置或 provider 调用失败按研究运行级失败处理。
 */
public final class ResearchService {

    private static final Duration TIMEOUT = Duration.ofSeconds(25);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private ResearchService() {}

    private record Config(String provider, String key, String cx, int maxSearches) {}

    public static Path configFile() {
        return Homes.clientDir().resolve("search.json");
    }

    public static Path keyFile(String provider) {
        return Homes.clientDir().resolve("keys").resolve("search-" + provider + ".key");
    }

    private static Config config() {
        try {
            Path file = configFile();
            if (!Files.exists(file)) {
                return null;
            }
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            String provider = o.has("provider") && o.get("provider").isJsonPrimitive()
                    ? o.get("provider").getAsString().strip().toLowerCase(Locale.ROOT) : "";
            if (provider.isBlank()) {
                return null;
            }
            Path key = keyFile(provider);
            String secret = Files.exists(key) ? Files.readString(key, StandardCharsets.UTF_8).strip() : "";
            if (secret.isBlank()) {
                return null;
            }
            String cx = o.has("cx") && o.get("cx").isJsonPrimitive() ? o.get("cx").getAsString().strip() : "";
            int max = o.has("maxSearches") && o.get("maxSearches").isJsonPrimitive()
                    ? Math.max(1, Math.min(4, o.get("maxSearches").getAsInt())) : 2;
            return new Config(provider, secret, cx, max);
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean available() {
        return config() != null;
    }

    /** 保存客户端搜索配置与密钥文件（密钥只写本机 config/numen/client/keys/）。 */
    public static void saveConfig(String provider, String cx, int maxSearches, String key) throws java.io.IOException {
        String p = provider == null ? "" : provider.strip().toLowerCase(Locale.ROOT);
        if (p.isBlank()) {
            throw new IllegalArgumentException("provider is required");
        }
        Path dir = Homes.clientDir();
        Files.createDirectories(dir);
        JsonObject o = new JsonObject();
        o.addProperty("provider", p);
        o.addProperty("cx", cx == null ? "" : cx.strip());
        o.addProperty("maxSearches", Math.max(1, Math.min(4, maxSearches)));
        Files.writeString(configFile(), o.toString(), StandardCharsets.UTF_8);
        Path keyPath = keyFile(p);
        Files.createDirectories(keyPath.getParent());
        Files.writeString(keyPath, key == null ? "" : key.strip(), StandardCharsets.UTF_8);
    }

    /** 用一次真实搜索检查 provider 与密钥是否可用；结果文字给主人看。 */
    public static void healthCheck(java.util.function.Consumer<String> done) {
        Config config = config();
        if (config == null) {
            done.accept("not configured (provider or key missing)");
            return;
        }
        CompletableFuture.supplyAsync(() -> {
            try {
                List<String> hits = search(config, "Minecraft");
                return hits.isEmpty() ? "provider reachable but returned no results" : "ok (" + hits.size() + " results)";
            } catch (Exception e) {
                return "failed: " + redact(e.getMessage());
            }
        }, NumenIo.executor()).whenComplete((text, error) -> done.accept(error == null ? text : "failed: " + error));
    }

    public static void research(String focus, Consumer<ResearchPort.Result> done) {
        Config config = config();
        if (config == null) {
            done.accept(ResearchPort.Result.runtimeFailure("no search provider is configured with a key"));
            return;
        }
        String topic = redact(focus);
        if (topic.isBlank()) {
            topic = "Minecraft survival guide for the current course milestone";
        }
        String finalTopic = topic;
        CompletableFuture.supplyAsync(() -> run(config, finalTopic), NumenIo.executor())
                .whenComplete((result, error) -> {
                    if (error != null) {
                        Throwable t = error;
                        while (t.getCause() != null && t.getCause() != t) {
                            t = t.getCause();
                        }
                        done.accept(ResearchPort.Result.runtimeFailure("research failed: " + redact(t.getMessage())));
                    } else {
                        done.accept(result);
                    }
                });
    }

    private static ResearchPort.Result run(Config config, String topic) {
        List<String> notes = new ArrayList<>();
        String query = topic;
        for (int step = 0; step < config.maxSearches(); step++) {
            List<String> hits;
            try {
                hits = search(config, query);
            } catch (Exception e) {
                return ResearchPort.Result.runtimeFailure("provider " + config.provider() + " failed: "
                        + redact(e.getMessage()) + "");
            }
            notes.addAll(hits);
            if (notes.size() >= 3) {
                break;
            }
            query = topic + " minecraft wiki";
        }
        if (notes.isEmpty()) {
            return ResearchPort.Result.runtimeFailure("no evidence was found for the research question");
        }
        String summary = String.join("; ", notes.stream().limit(4).toList());
        return ResearchPort.Result.success(ResearchTool.sanitize(summary));
    }

    private static List<String> search(Config config, String query) throws Exception {
        return switch (config.provider()) {
            case "tavily" -> tavily(config, query);
            case "bocha" -> bocha(config, query);
            case "google" -> google(config, query);
            default -> throw new IllegalArgumentException("unsupported search provider '" + config.provider() + "'");
        };
    }

    private static List<String> tavily(Config config, String query) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("api_key", config.key());
        body.addProperty("query", query);
        body.addProperty("max_results", 5);
        body.addProperty("search_depth", "basic");
        JsonObject resp = postJson("https://api.tavily.com/search", body, null);
        List<String> out = new ArrayList<>();
        if (resp.has("results") && resp.get("results").isJsonArray()) {
            for (JsonElement e : resp.getAsJsonArray("results")) {
                JsonObject o = e.getAsJsonObject();
                String title = str(o, "title");
                String content = str(o, "content");
                if (!content.isBlank()) {
                    out.add(truncate(title.isBlank() ? content : title + ": " + content, 140));
                }
            }
        }
        return out;
    }

    private static List<String> bocha(Config config, String query) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("query", query);
        body.addProperty("summary", true);
        body.addProperty("count", 5);
        JsonObject resp = postJson("https://api.bochaai.com/v1/web-search", body, "Bearer " + config.key());
        List<String> out = new ArrayList<>();
        if (resp.has("data") && resp.get("data").isJsonObject()) {
            JsonObject data = resp.getAsJsonObject("data");
            if (data.has("webPages") && data.get("webPages").isJsonObject()
                    && data.getAsJsonObject("webPages").has("value")) {
                for (JsonElement e : data.getAsJsonObject("webPages").getAsJsonArray("value")) {
                    JsonObject o = e.getAsJsonObject();
                    String snippet = str(o, "snippet");
                    if (!snippet.isBlank()) {
                        out.add(truncate(snippet, 140));
                    }
                }
            }
        }
        return out;
    }

    private static List<String> google(Config config, String query) throws Exception {
        if (config.cx().isBlank()) {
            throw new IllegalArgumentException("google search needs a cx in search.json");
        }
        String url = "https://www.googleapis.com/customsearch/v1?key=" + enc(config.key()) + "&cx=" + enc(config.cx())
                + "&q=" + enc(query) + "&num=5";
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).GET().build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        JsonObject resp = JsonParser.parseString(response.body()).getAsJsonObject();
        List<String> out = new ArrayList<>();
        if (resp.has("items") && resp.get("items").isJsonArray()) {
            for (JsonElement e : resp.getAsJsonArray("items")) {
                JsonObject o = e.getAsJsonObject();
                String snippet = str(o, "snippet");
                if (!snippet.isBlank()) {
                    out.add(truncate(snippet, 140));
                }
            }
        }
        return out;
    }

    private static JsonObject postJson(String url, JsonObject body, String authorization) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        HttpResponse<String> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static String truncate(String s, int max) {
        String t = s.replaceAll("\\s+", " ").strip();
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** 外发查询脱敏：去掉 URL/服务器地址、IP、端口、密钥形态与坐标，留下任务相关关键词。 */
    public static String redact(String text) {
        if (text == null) {
            return "";
        }
        String s = text.strip();
        s = s.replaceAll("(?i)(https?://|file://)\\S+", " ");
        s = s.replaceAll("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b", " ");
        s = s.replaceAll("\\b[\\w.-]+\\.(com|net|org|cn|io|gg|me|top|xyz)(:\\d+)?\\b", " ");
        s = s.replaceAll("(?i)\\b(sk|key|token|secret)[-_a-z0-9]{6,}\\b", " ");
        s = s.replaceAll("-?\\d+(\\.\\d+)?\\s*[, ]+\\s*-?\\d+(\\.\\d+)?\\s*[, ]+\\s*-?\\d+(\\.\\d+)?", " ");
        s = s.replaceAll("[`<>]", " ");
        s = s.replaceAll("\\s+", " ").strip();
        return s.length() <= 240 ? s : s.substring(0, 240);
    }
}
