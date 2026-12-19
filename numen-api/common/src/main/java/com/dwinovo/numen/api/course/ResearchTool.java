package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.agent.llm.ToolOutcome;
import com.dwinovo.numen.api.agent.tool.NumenTool;
import com.dwinovo.numen.api.agent.tool.Schema;
import com.dwinovo.numen.api.agent.tool.ToolCall;
import com.dwinovo.numen.api.agent.tool.ToolHints;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Map;

/**
 * 只读 NumenTool {@code Research}：经主人客户端的 {@link ResearchPort} 做有界多步搜索，只把不超过 300 字的
 * 自然语言 summary 交给主循环。没有 Lua、身体、权限或 Todo 写入能力。
 */
public final class ResearchTool implements NumenTool {

    public static final String NAME = "Research";
    public static final int MAX_SUMMARY_CHARS = 300;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "Does bounded web research for a problem you cannot resolve from what you already know. "
                + "It searches, reads, reasons and searches again, then returns only a short summary (at most 300 "
                + "characters) for your next decision; the full notes stay out of your context.\n"
                + "- Call it when you are unsure how to obtain an item, where a structure appears, or why an attempt "
                + "keeps failing. Do not call it for facts visible in your own world or inventory.\n"
                + "- It is read-only: it changes nothing and is allowed before your first physical action.\n"
                + "- A provider/auth/quota/budget/evidence failure ends the current run; do not retry it in the same run.";
    }

    @Override
    public ToolHints hints() {
        return new ToolHints("Research online", true, false, true, false);
    }

    @Override
    public Map<String, Object> parameterSchema() {
        return Schema.object()
                .optionalString("focus", "What you need to find out, in one short sentence. No player names, "
                        + "server addresses, coordinates or secrets.")
                .build();
    }

    @Override
    public void invoke(ToolCall call) {
        ResearchPort port = call.ctx() == null ? null : call.ctx().research();
        if (port == null || !port.available()) {
            call.complete(ToolOutcome.researchFailed("Research failed: no search provider is configured and available "
                    + "on the owner's client."));
            return;
        }
        String focus = "";
        try {
            JsonObject args = call.args();
            JsonElement el = args.get("focus");
            if (el != null && el.isJsonPrimitive()) {
                focus = el.getAsString();
            }
        } catch (RuntimeException bad) {
            call.complete(ToolOutcome.failure("invalid arguments: " + bad.getMessage()));
            return;
        }
        try {
            port.research(focus, result -> {
                if (result.runtimeFailure()) {
                    call.complete(ToolOutcome.researchFailed("Research failed: " + result.detail()));
                } else if (!result.ok()) {
                    call.complete(ToolOutcome.failure(result.detail()));
                } else {
                    call.complete(ToolOutcome.success(sanitize(result.summary())));
                }
            });
        } catch (RuntimeException e) {
            call.complete(ToolOutcome.researchFailed("Research failed: " + e.getMessage()));
        }
    }

    static String sanitize(String summary) {
        String s = summary == null ? "" : summary.strip();
        if (s.length() <= MAX_SUMMARY_CHARS) {
            return s;
        }
        return s.substring(0, MAX_SUMMARY_CHARS - 1) + "…";
    }

    @Override
    public boolean reportsRunFailure(String resultJson) {
        return ToolOutcome.RESEARCH_FAILED.equals(ToolOutcome.runEnd(resultJson));
    }
}
