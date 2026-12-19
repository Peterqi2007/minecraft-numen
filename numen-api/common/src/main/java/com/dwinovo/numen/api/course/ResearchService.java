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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.io.InputStream;

/**
 * 主人客户端上的研究服务：从 {@code config/numen/client/search.json} 读 provider 配置，从
 * {@code config/numen/client/keys/} 读密钥（不进入服务端配置、存档、日志或消息），有界执行
 * “搜索—阅读—再搜索”。只启用已实现并可验证的 provider 适配器（DeepSeek Search / Tavily / Bocha / Google CSE）；
 * 未配置或 provider 调用失败按研究运行级失败处理。
 */
public final class ResearchService {

    private static final Duration TIMEOUT = Duration.ofSeconds(25);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private ResearchService() {}

    private record Config(String provider, String key, String cx, int maxSearches) {}

    private record Hit(String title, String snippet, String url) {}

    /** 网页读取的来源白名单（主机名精确匹配或子域）；不在名单里的结果只用搜索片段，不抓取正文。 */
    private static final Set<String> PAGE_ALLOWLIST = Set.of(
            "minecraft.wiki", "zh.minecraft.wiki", "minecraft.fandom.com", "minecraft.net", "www.minecraft.net",
            "mcmod.cn", "www.mcmod.cn", "github.com", "raw.githubusercontent.com", "modrinth.com", "www.modrinth.com",
            "curseforge.com", "www.curseforge.com");
    private static final int MAX_PAGE_BYTES = 200_000;
    private static final int MAX_REDIRECTS = 3;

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
        if (key != null && !key.isBlank()) {
            Path keyPath = keyFile(p);
            Files.createDirectories(keyPath.getParent());
            Files.writeString(keyPath, key.strip(), StandardCharsets.UTF_8);
        }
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
                List<Hit> hits = search(config, "Minecraft");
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
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        List<Hit> hits = new ArrayList<>();
        String query = topic;
        for (int step = 0; step < config.maxSearches(); step++) {
            if (System.nanoTime() > deadline) {
                return ResearchPort.Result.runtimeFailure("research time budget exceeded");
            }
            List<Hit> found;
            try {
                found = search(config, query);
            } catch (Exception e) {
                return ResearchPort.Result.runtimeFailure("provider " + config.provider() + " failed: "
                        + redact(e.getMessage()) + "");
            }
            hits.addAll(found);
            if (hits.size() >= 3) {
                break;
            }
            query = topic + " minecraft wiki";
        }
        if (hits.isEmpty()) {
            return ResearchPort.Result.runtimeFailure("no evidence was found for the research question");
        }
        List<String> notes = new ArrayList<>();
        notes.addAll(hits.stream().limit(4)
                .map(h -> truncate(h.title().isBlank() ? h.snippet() : h.title() + ": " + h.snippet(), 140)).toList());
        // 只读白名单内的网页正文，逐跳校验、无凭证、限时限量；网页读取失败只退化为已有搜索片段，不吞掉整次研究。
        for (Hit hit : hits.stream().limit(2).toList()) {
            if (System.nanoTime() > deadline) {
                break;
            }
            if (!notes.isEmpty() && notes.size() >= 4) {
                break;
            }
            String page = fetchPage(hit.url());
            if (page != null && !page.isBlank()) {
                notes.add(truncate(page, 140));
            }
        }
        String summary = String.join("; ", notes.stream().limit(5).toList());
        return ResearchPort.Result.success(ResearchTool.sanitize(summary));
    }

    private static List<Hit> search(Config config, String query) throws Exception {
        return switch (config.provider()) {
            case "deepseek" -> deepseek(config, query);
            case "tavily" -> tavily(config, query);
            case "bocha" -> bocha(config, query);
            case "google" -> google(config, query);
            default -> throw new IllegalArgumentException("unsupported search provider '" + config.provider() + "'");
        };
    }

    private static List<Hit> deepseek(Config config, String query) throws Exception {
        String q = query.length() > 128 ? query.substring(0, 128) : query;
        JsonObject body = new JsonObject();
        body.addProperty("query", q);
        body.addProperty("count", 5);
        body.addProperty("need_content", false);
        JsonObject resp = postJson("https://api.deepseek.com/v1/tools/search", body, "Bearer " + config.key());
        List<Hit> out = new ArrayList<>();
        if (resp.has("results") && resp.get("results").isJsonArray()) {
            for (JsonElement e : resp.getAsJsonArray("results")) {
                JsonObject o = e.getAsJsonObject();
                String snippet = str(o, "summary");
                if (snippet.isBlank()) snippet = str(o, "snippet");
                if (snippet.isBlank()) snippet = str(o, "content");
                if (!snippet.isBlank()) {
                    out.add(new Hit(str(o, "title"), snippet, str(o, "url")));
                }
            }
        }
        return out;
    }

    private static List<Hit> tavily(Config config, String query) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("api_key", config.key());
        body.addProperty("query", query);
        body.addProperty("max_results", 5);
        body.addProperty("search_depth", "basic");
        JsonObject resp = postJson("https://api.tavily.com/search", body, null);
        List<Hit> out = new ArrayList<>();
        if (resp.has("results") && resp.get("results").isJsonArray()) {
            for (JsonElement e : resp.getAsJsonArray("results")) {
                JsonObject o = e.getAsJsonObject();
                String title = str(o, "title");
                String content = str(o, "content");
                if (!content.isBlank()) {
                    out.add(new Hit(title, content, str(o, "url")));
                }
            }
        }
        return out;
    }

    private static List<Hit> bocha(Config config, String query) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("query", query);
        body.addProperty("summary", true);
        body.addProperty("count", 5);
        JsonObject resp = postJson("https://api.bochaai.com/v1/web-search", body, "Bearer " + config.key());
        List<Hit> out = new ArrayList<>();
        if (resp.has("data") && resp.get("data").isJsonObject()) {
            JsonObject data = resp.getAsJsonObject("data");
            if (data.has("webPages") && data.get("webPages").isJsonObject()
                    && data.getAsJsonObject("webPages").has("value")) {
                for (JsonElement e : data.getAsJsonObject("webPages").getAsJsonArray("value")) {
                    JsonObject o = e.getAsJsonObject();
                    String snippet = str(o, "snippet");
                    if (!snippet.isBlank()) {
                        out.add(new Hit(str(o, "name"), snippet, str(o, "url")));
                    }
                }
            }
        }
        return out;
    }

    private static List<Hit> google(Config config, String query) throws Exception {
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
        List<Hit> out = new ArrayList<>();
        if (resp.has("items") && resp.get("items").isJsonArray()) {
            for (JsonElement e : resp.getAsJsonArray("items")) {
                JsonObject o = e.getAsJsonObject();
                String snippet = str(o, "snippet");
                if (!snippet.isBlank()) {
                    out.add(new Hit(str(o, "title"), snippet, str(o, "link")));
                }
            }
        }
        return out;
    }

    /**
     * 读取白名单站点的一页正文：只接受 https、不允许凭证、不跟随跨白名单跳转（每一跳都校验），失败返回 null。
     */
    private static String fetchPage(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                        || !allowedHost(uri.getHost()) || uri.getUserInfo() != null) {
                    return null;
                }
                HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
                        .header("User-Agent", "NumenResearch/0.1 (read-only)")
                        .GET().build();
                HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
                int code = response.statusCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = response.headers().firstValue("Location").orElse(null);
                    if (location == null || location.isBlank()) {
                        return null;
                    }
                    uri = uri.resolve(location.trim());
                    continue;
                }
                if (code / 100 != 2) {
                    return null;
                }
                byte[] bytes;
                try (InputStream in = response.body()) {
                    bytes = in.readNBytes(MAX_PAGE_BYTES);
                }
                String html = new String(bytes, StandardCharsets.UTF_8);
                String text = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
                        .replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").strip();
                return text.isBlank() ? null : text;
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    static boolean allowedHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        for (String allowed : PAGE_ALLOWLIST) {
            if (h.equals(allowed) || h.endsWith("." + allowed)) {
                return true;
            }
        }
        return false;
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
