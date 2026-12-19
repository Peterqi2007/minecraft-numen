package com.dwinovo.numen.api.course;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CourseRulesTest {

    private static CourseState state() {
        CourseState s = CourseState.fresh("w", UUID.randomUUID());
        s.themeId = "minecraft:story";
        s.checker = Checker.ADVANCEMENT;
        s.currentMilestoneId = "minecraft:story/iron_tools";
        s.curriculumRevision = 3;
        return s;
    }

    @Test
    void notDoneIsNotDoneAndNeverAdvances() {
        CourseRules.Decision d = CourseRules.precheck(state(), "minecraft:story/iron_tools", 3, true, false);
        assertEquals(ReviewResult.NOT_DONE, d.result());
    }

    @Test
    void staleRevisionIsStaleUnlessItMatchesTheLastConfirmation() {
        CourseState s = state();
        assertEquals(ReviewResult.STALE,
                CourseRules.precheck(s, "minecraft:story/iron_tools", 2, true, true).result());
        s.lastConfirmedReview = new CourseState.LastConfirmedReview();
        s.lastConfirmedReview.advancementId = "minecraft:story/smelt_iron";
        s.lastConfirmedReview.revision = 2;
        assertEquals(ReviewResult.ALREADY_CONFIRMED,
                CourseRules.precheck(s, "minecraft:story/smelt_iron", 2, true, true).result());
        assertEquals(ReviewResult.STALE,
                CourseRules.precheck(s, "minecraft:story/iron_tools", 2, true, true).result());
    }

    @Test
    void wrongMilestoneMissingAdvancementAndWrongCheckerAreRejected() {
        assertEquals(ReviewResult.STALE,
                CourseRules.precheck(state(), "minecraft:story/smelt_iron", 3, true, true).result());
        assertEquals(ReviewResult.ERROR,
                CourseRules.precheck(state(), "minecraft:story/iron_tools", 3, false, false).result());
        CourseState s = state();
        s.checker = Checker.GOAL_STEWARD;
        assertEquals(ReviewResult.STALE,
                CourseRules.precheck(s, "minecraft:story/iron_tools", 3, true, true).result());
    }

    @Test
    void aCompletedCurrentMilestonePassesPrecheck() {
        assertNull(CourseRules.precheck(state(), "minecraft:story/iron_tools", 3, true, true).result());
        assertEquals(ReviewResult.STALE, CourseRules.precheck(state(), "", 3, true, true).result());
    }
}
