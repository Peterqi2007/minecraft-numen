package com.dwinovo.numen.api.course;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 一个课程主题：稳定 id、来源、简介与可用检查方式。
 * 建筑主题与自定义主题只有 GOAL_STEWARD；原版/模组成就主题可在两种检查方式之间切换。
 */
public final class CourseTheme {

    public String id = "";
    public String name = "";
    public String description = "";
    /** 来源：原版命名空间、模组 id 或 custom。 */
    public String source = "";
    public Set<Checker> checkers = new LinkedHashSet<>();
    public boolean builtIn;

    public static CourseTheme of(String id, String name, String description, String source,
                                 Set<Checker> checkers, boolean builtIn) {
        CourseTheme t = new CourseTheme();
        t.id = id;
        t.name = name == null ? id : name;
        t.description = description == null ? "" : description;
        t.source = source == null ? "" : source;
        t.checkers = new LinkedHashSet<>(checkers);
        t.builtIn = builtIn;
        return t;
    }

    public boolean allows(Checker checker) {
        return checkers.contains(checker);
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("name", name);
        o.addProperty("description", description);
        o.addProperty("source", source);
        o.addProperty("builtIn", builtIn);
        JsonArray arr = new JsonArray();
        checkers.forEach(c -> arr.add(c.name()));
        o.add("checkers", arr);
        return o;
    }

    public static CourseTheme fromJson(JsonObject o) {
        CourseTheme t = new CourseTheme();
        t.id = str(o, "id");
        t.name = str(o, "name");
        t.description = str(o, "description");
        t.source = str(o, "source");
        t.builtIn = o.has("builtIn") && o.get("builtIn").isJsonPrimitive() && o.get("builtIn").getAsBoolean();
        if (o.has("checkers") && o.get("checkers").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("checkers")) {
                try {
                    t.checkers.add(Checker.valueOf(e.getAsString()));
                } catch (RuntimeException ignored) {
                }
            }
        }
        return t;
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }
}
