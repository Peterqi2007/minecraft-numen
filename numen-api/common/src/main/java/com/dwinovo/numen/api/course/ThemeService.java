package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.store.Atomic;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 主题目录：内置主题（由服务端 advancement 树 + 建筑主题提供）与玩家自定义主题（持久化到
 * {@code <世界存档>/numen/p3/themes.json}）。
 *
 * <p>主题 id 稳定；改名/删除自定义主题不改变进行中课程的稳定 id（课程保留旧 id，按 STALE 处理）。
 * 自主模式未退出时拒绝一切编辑；权限校验由调用它的服务端入口负责。
 */
public final class ThemeService {

    private final Path file;
    /** 自定义主题（持久化部分）。 */
    private final Map<String, CourseTheme> custom = new LinkedHashMap<>();
    /** 内置主题（每次从服务端 advancement 树重建，不落盘）。 */
    private final Map<String, CourseTheme> builtIn = new LinkedHashMap<>();

    public ThemeService(Path worldNumenDir) {
        this.file = worldNumenDir.resolve("p3").resolve("themes.json");
        load();
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.has("themes") && root.get("themes").isJsonArray()) {
                for (JsonElement e : root.getAsJsonArray("themes")) {
                    if (e.isJsonObject()) {
                        CourseTheme t = CourseTheme.fromJson(e.getAsJsonObject());
                        if (!t.id.isBlank()) {
                            custom.put(t.id, t);
                        }
                    }
                }
            }
        } catch (RuntimeException | IOException e) {
            Constants.LOG.warn("[numen-course] could not read themes from {}: {}", file, e.toString());
        }
    }

    private void persist() {
        JsonObject root = new JsonObject();
        JsonArray arr = new JsonArray();
        custom.values().forEach(t -> arr.add(t.toJson()));
        root.add("themes", arr);
        Atomic.write(file, root.toString());
    }

    /** 替换内置主题（服务端根据当前 advancement 树重建时调用）。内置主题不写文件。 */
    public void replaceBuiltIn(List<CourseTheme> themes) {
        builtIn.clear();
        for (CourseTheme t : themes) {
            builtIn.put(t.id, t);
        }
    }

    public List<CourseTheme> all() {
        List<CourseTheme> out = new ArrayList<>(builtIn.values());
        out.addAll(custom.values());
        return out;
    }

    public Optional<CourseTheme> find(String id) {
        if (id == null) {
            return Optional.empty();
        }
        CourseTheme t = builtIn.get(id);
        if (t == null) {
            t = custom.get(id);
        }
        return Optional.ofNullable(t);
    }

    public boolean canEdit(String id) {
        return !builtIn.containsKey(id);
    }

    /** 新增自定义主题。id 必须稳定且唯一。 */
    public synchronized CourseTheme addCustom(String name, String description, String source, Set<Checker> checkers,
                                              boolean autonomousActive) {
        if (autonomousActive) {
            throw new IllegalStateException("autonomous mode is active; exit it before editing themes");
        }
        String id = "custom:" + java.util.UUID.randomUUID();
        CourseTheme t = CourseTheme.of(id, name, description, source == null || source.isBlank() ? "custom" : source,
                checkers, false);
        if (t.checkers.isEmpty()) {
            t.checkers.add(Checker.GOAL_STEWARD);
        }
        custom.put(id, t);
        persist();
        return t;
    }

    public synchronized CourseTheme updateCustom(String id, String name, String description, Checker checker,
                                                 boolean autonomousActive) {
        if (autonomousActive) {
            throw new IllegalStateException("autonomous mode is active; exit it before editing themes");
        }
        CourseTheme t = custom.get(id);
        if (t == null) {
            throw new IllegalArgumentException("no editable theme with id " + id);
        }
        if (name != null && !name.isBlank()) {
            t.name = name;
        }
        if (description != null) {
            t.description = description;
        }
        if (checker != null) {
            if (!t.allows(checker)) {
                throw new IllegalArgumentException("theme " + id + " does not allow checker " + checker);
            }
            // 检查方式存在课程状态里；主题检查这里只验证允许值。
        }
        persist();
        return t;
    }

    public synchronized void deleteCustom(String id, boolean autonomousActive) {
        if (autonomousActive) {
            throw new IllegalStateException("autonomous mode is active; exit it before editing themes");
        }
        if (!custom.containsKey(id)) {
            throw new IllegalArgumentException("no editable theme with id " + id);
        }
        custom.remove(id);
        persist();
    }
}
