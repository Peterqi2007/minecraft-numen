package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.agent.provider.AssistantTurn;
import com.dwinovo.numen.api.agent.provider.LlmToolCall;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * 独立选题调用的数据与纯逻辑：服务端冻结的候选集（经 CourseStatePayload.selectionJson 送到客户端）、
 * 选题状态包文字、以及从模型回复里取出 CourseSelectMilestone 的选择。
 *
 * <p>只解析 CourseSelectMilestone 工具参数；自然语言里写的选择不生效。选题调用不进入主 AgentLoop。
 */
public final class CourseMilestoneSelection {

    public static final String TOOL_NAME = "CourseSelectMilestone";

    public record Candidate(String id, String name, String description, int score, int level, String relation) {
        public Candidate {
            id = id == null ? "" : id;
            name = name == null ? "" : name;
            description = description == null ? "" : description;
            relation = relation == null ? "" : relation;
        }
    }

    public record Request(String selectionId, String reason, String anchorId, String themeId, String themeName,
                          long themeVisitId, long revision, int score, int threshold, int remainingScore,
                          int stagnantRuns, List<String> failedMilestones, List<Candidate> candidates) {
        public Request {
            selectionId = selectionId == null ? "" : selectionId;
            reason = reason == null ? "" : reason;
            anchorId = anchorId == null ? "" : anchorId;
            themeId = themeId == null ? "" : themeId;
            themeName = themeName == null ? "" : themeName;
            failedMilestones = failedMilestones == null ? List.of() : List.copyOf(failedMilestones);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
        }

        public Candidate candidate(String id) {
            if (id == null) {
                return null;
            }
            for (Candidate c : candidates) {
                if (c.id().equals(id)) {
                    return c;
                }
            }
            return null;
        }

        public List<String> candidateIds() {
            List<String> ids = new ArrayList<>();
            for (Candidate c : candidates) {
                ids.add(c.id());
            }
            return ids;
        }

        public Request localized(UnaryOperator<String> localizer) {
            if (localizer == null) {
                return this;
            }
            List<Candidate> localizedCandidates = new ArrayList<>();
            for (Candidate c : candidates) {
                localizedCandidates.add(new Candidate(c.id(), localizer.apply(c.name()), localizer.apply(c.description()),
                        c.score(), c.level(), c.relation()));
            }
            return new Request(selectionId, reason, anchorId, themeId, localizer.apply(themeName), themeVisitId,
                    revision, score, threshold, remainingScore, stagnantRuns, failedMilestones, localizedCandidates);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("selectionId", selectionId);
            o.addProperty("reason", reason);
            o.addProperty("anchorId", anchorId);
            o.addProperty("themeId", themeId);
            o.addProperty("themeName", themeName);
            o.addProperty("themeVisitId", themeVisitId);
            o.addProperty("revision", revision);
            o.addProperty("score", score);
            o.addProperty("threshold", threshold);
            o.addProperty("remainingScore", remainingScore);
            o.addProperty("stagnantRuns", stagnantRuns);
            JsonArray failed = new JsonArray();
            failedMilestones.forEach(failed::add);
            o.add("failedMilestones", failed);
            JsonArray arr = new JsonArray();
            for (Candidate c : candidates) {
                JsonObject co = new JsonObject();
                co.addProperty("id", c.id());
                co.addProperty("name", c.name());
                co.addProperty("description", c.description());
                co.addProperty("score", c.score());
                co.addProperty("level", c.level());
                co.addProperty("relation", c.relation());
                arr.add(co);
            }
            o.add("candidates", arr);
            return o;
        }
    }

    private CourseMilestoneSelection() {}

    public static String toJson(Request request) {
        return request == null ? "" : request.toJson().toString();
    }

    public static Request fromJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            return parsed.isJsonObject() ? fromJson(parsed.getAsJsonObject()) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static Request fromJson(JsonObject o) {
        if (o == null) {
            return null;
        }
        List<String> failed = new ArrayList<>();
        if (o.has("failedMilestones") && o.get("failedMilestones").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("failedMilestones")) {
                if (e.isJsonPrimitive()) {
                    failed.add(e.getAsString());
                }
            }
        }
        List<Candidate> candidates = new ArrayList<>();
        if (o.has("candidates") && o.get("candidates").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("candidates")) {
                if (!e.isJsonObject()) {
                    continue;
                }
                JsonObject c = e.getAsJsonObject();
                candidates.add(new Candidate(str(c, "id"), str(c, "name"), str(c, "description"),
                        num(c, "score"), num(c, "level"), str(c, "relation")));
            }
        }
        return new Request(str(o, "selectionId"), str(o, "reason"), str(o, "anchorId"), str(o, "themeId"),
                str(o, "themeName"), numLong(o, "themeVisitId"), numLong(o, "revision"), num(o, "score"),
                num(o, "threshold"), num(o, "remainingScore"), num(o, "stagnantRuns"), failed, candidates);
    }

    /** 用户状态包的可读文字（模型指令 + 选题状态）。名称/简介由客户端按当前语言本地化后再传入。 */
    public static String packText(Request request) {
        StringBuilder sb = new StringBuilder();
        sb.append("<course_selection_task>\n");
        sb.append("You are choosing the next milestone of the current fixed-achievement course theme. ");
        sb.append("This is an isolated selection call, not a normal course run: do not act in the world and do not use ")
                .append("any tool other than ").append(TOOL_NAME).append(". ");
        sb.append("Choose exactly one of the frozen candidates below and call ").append(TOOL_NAME)
                .append(" with its advancementId. A free-text answer is not a choice.\n");
        sb.append("</course_selection_task>\n");
        sb.append("<course_selection>\n");
        sb.append("  <theme id=\"").append(xml(request.themeId())).append("\" name=\"")
                .append(xml(request.themeName())).append("\"/>\n");
        sb.append("  <reason>").append(xml(request.reason())).append("</reason>\n");
        sb.append("  <score>").append(request.score()).append("</score>\n");
        sb.append("  <threshold>").append(request.threshold()).append("</threshold>\n");
        sb.append("  <remaining_score>").append(request.remainingScore()).append("</remaining_score>\n");
        sb.append("  <anchor>").append(xml(request.anchorId())).append("</anchor>\n");
        sb.append("  <failed_milestones>").append(xml(String.join(", ", request.failedMilestones())))
                .append("</failed_milestones>\n");
        sb.append("  <stagnant_runs>").append(request.stagnantRuns()).append("</stagnant_runs>\n");
        sb.append("  <selection_context>").append(xml(contextText(request))).append("</selection_context>\n");
        sb.append("  <candidates>\n");
        for (Candidate c : request.candidates()) {
            sb.append("    <candidate id=\"").append(xml(c.id())).append("\" score=\"").append(c.score())
                    .append("\" level=\"").append(c.level()).append("\" relation=\"").append(xml(c.relation()))
                    .append("\" qualified=\"true\">\n");
            sb.append("      <name>").append(xml(c.name())).append("</name>\n");
            sb.append("      <description>").append(xml(c.description())).append("</description>\n");
            sb.append("    </candidate>\n");
        }
        sb.append("  </candidates>\n");
        sb.append("</course_selection>");
        return sb.toString();
    }

    private static String contextText(Request request) {
        return switch (request.reason()) {
            case "INITIAL" -> "A new theme visit just started; previously completed achievements are baseline and do "
                    + "not score this visit. Choose the first target milestone from the qualified candidates.";
            case "TARGET_DONE" -> "The anchor milestone was just completed; candidates are the nearest qualified "
                    + "descendants, or the qualified fallback set when no descendant qualifies.";
            case "STAGNATION" -> "The anchor milestone was marked failed after "
                    + CourseFlow.STAGNANT_RUNS_TO_FAIL + " complete runs without new points. Failed milestones are "
                    + "excluded from this choice; a third failed milestone or no remaining candidate switches theme.";
            default -> "Choose the next qualified milestone from the frozen candidate list.";
        };
    }

    /**
     * 从模型回复里取出 CourseSelectMilestone 的选择；没有调用、参数非法或不在冻结候选集里返回空串。
     * 自然语言内容不解析。只取第一条 CourseSelectMilestone 调用。
     */
    public static String parseChoice(AssistantTurn turn, Request request) {
        if (turn == null || request == null) {
            return "";
        }
        for (LlmToolCall call : turn.toolCalls()) {
            if (!TOOL_NAME.equals(call.name())) {
                continue;
            }
            try {
                JsonElement parsed = JsonParser.parseString(call.arguments());
                if (!parsed.isJsonObject()) {
                    return "";
                }
                JsonObject args = parsed.getAsJsonObject();
                String id = args.has("advancementId") && args.get("advancementId").isJsonPrimitive()
                        ? args.get("advancementId").getAsString() : "";
                return request.candidate(id) == null ? "" : id;
            } catch (RuntimeException e) {
                return "";
            }
        }
        return "";
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static int num(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsInt() : 0;
    }

    private static long numLong(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsLong() : 0L;
    }

    private static String xml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
