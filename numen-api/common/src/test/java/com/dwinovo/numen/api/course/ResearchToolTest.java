package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.agent.llm.ToolOutcome;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResearchToolTest {

    @Test
    void summaryIsCappedAt300Characters() {
        String longText = "a".repeat(500);
        String summary = ResearchTool.sanitize(longText);
        assertEquals(ResearchTool.MAX_SUMMARY_CHARS, summary.length());
    }

    @Test
    void onlyTheTrustedResearchFailureEnvelopeEndsTheRun() {
        ResearchTool tool = new ResearchTool();
        String failed = ToolOutcome.researchFailed("no provider");
        assertTrue(tool.reportsRunFailure(failed));
        assertFalse(tool.reportsRunFailure(ToolOutcome.failure("ordinary failure")));
        assertFalse(tool.reportsRunFailure(ToolOutcome.success("done")));
        assertEquals(ToolOutcome.RESEARCH_FAILED, ToolOutcome.runEnd(failed));
        assertTrue(ToolOutcome.failed(failed));
    }

    @Test
    void outboundQueriesAreRedacted() {
        String redacted = ResearchService.redact("find iron at -123 64 456 near play.example.com:25565 with sk-abcdef123456");
        assertFalse(redacted.contains("-123 64 456"), redacted);
        assertFalse(redacted.contains("play.example.com"), redacted);
        assertFalse(redacted.contains("sk-abcdef123456"), redacted);
        assertTrue(redacted.contains("find iron"), redacted);
    }

    @Test
    void pageHostsMustBeOnTheWhitelistExactlyOrAsASubdomain() {
        assertTrue(ResearchService.allowedHost("minecraft.wiki"));
        assertTrue(ResearchService.allowedHost("zh.minecraft.wiki"));
        assertTrue(ResearchService.allowedHost("www.mcmod.cn"));
        assertTrue(ResearchService.allowedHost("github.com"));
        assertFalse(ResearchService.allowedHost("evil.com"));
        assertFalse(ResearchService.allowedHost("minecraft.wiki.evil.com"));
        assertFalse(ResearchService.allowedHost("notgithub.com"));
    }
}
