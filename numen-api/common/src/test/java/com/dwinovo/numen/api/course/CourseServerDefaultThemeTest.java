package com.dwinovo.numen.api.course;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CourseServerDefaultThemeTest {

    private static CourseTheme achievementRoot(String id) {
        return CourseTheme.of(id, id, "", "test",
                Set.of(Checker.ADVANCEMENT, Checker.GOAL_STEWARD), true);
    }

    @Test
    void theRealMinecraftStoryRootIsPreferredOverEarlierCatalogThemes() {
        List<CourseTheme> catalog = List.of(
                achievementRoot("farmersdelight:main/root"),
                achievementRoot("minecraft:adventure/root"),
                achievementRoot("minecraft:story/root"),
                achievementRoot("minecraft:nether/root"));

        // 内置主题 id 是 advancement 根节点 id；旧的 "minecraft:story" 不在主题目录里。
        assertEquals("minecraft:story/root", CourseServer.MINECRAFT_STORY_THEME);
        assertEquals("minecraft:story/root", CourseServer.pickDefaultTheme(catalog, id -> true));
    }

    @Test
    void theFirstUnfinishedAchievementThemeIsUsedWhenTheStoryRootIsAbsentOrFinished() {
        List<CourseTheme> catalog = List.of(
                achievementRoot("farmersdelight:main/root"),
                achievementRoot("minecraft:adventure/root"));
        assertEquals("farmersdelight:main/root", CourseServer.pickDefaultTheme(catalog, id -> true));

        List<CourseTheme> withFinishedStory = List.of(
                achievementRoot("minecraft:story/root"),
                achievementRoot("minecraft:adventure/root"));
        assertEquals("minecraft:adventure/root",
                CourseServer.pickDefaultTheme(withFinishedStory, id -> !id.equals("minecraft:story/root")));
    }

    @Test
    void openTopicThemesAreNotDefaultAchievementThemes() {
        List<CourseTheme> catalog = List.of(
                CourseTheme.of("builtin:building", "Building", "", "builtin",
                        Set.of(Checker.GOAL_STEWARD), true),
                CourseTheme.of("custom:only-open", "Only open", "", "custom",
                        Set.of(Checker.GOAL_STEWARD), false),
                achievementRoot("minecraft:story/root"));
        assertEquals("minecraft:story/root", CourseServer.pickDefaultTheme(catalog, id -> true));
    }
}
