package com.dwinovo.numen.api.course;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ThemeServiceTest {

    @TempDir
    Path temp;

    @Test
    void builtInThemesAreReadOnlyAndCustomThemesPersist() {
        ThemeService themes = new ThemeService(temp);
        themes.replaceBuiltIn(List.of(CourseTheme.of("minecraft:story/root", "Minecraft", "desc", "minecraft",
                Set.of(Checker.ADVANCEMENT, Checker.GOAL_STEWARD), true)));
        assertTrue(themes.find("minecraft:story/root").isPresent());
        assertFalse(themes.canEdit("minecraft:story/root"));
        CourseTheme made = themes.addCustom("My theme", "walk around", "custom",
                Set.of(Checker.GOAL_STEWARD), false);
        assertTrue(made.id.startsWith("custom:"));
        assertTrue(themes.canEdit(made.id));
        ThemeService reopened = new ThemeService(temp);
        assertTrue(reopened.find(made.id).isPresent());
        assertEquals("My theme", reopened.find(made.id).get().name);
    }

    @Test
    void editingIsRefusedWhileAutonomousModeIsActive() {
        ThemeService themes = new ThemeService(temp);
        CourseTheme made = themes.addCustom("t", "d", "custom", Set.of(Checker.GOAL_STEWARD), false);
        assertThrows(IllegalStateException.class, () -> themes.updateCustom(made.id, "new", null, null, true));
        assertThrows(IllegalStateException.class, () -> themes.deleteCustom(made.id, true));
        assertThrows(IllegalStateException.class, () -> themes.addCustom("x", "", "custom",
                Set.of(Checker.GOAL_STEWARD), true));
    }

    @Test
    void onlyAllowedCheckersAreAccepted() {
        ThemeService themes = new ThemeService(temp);
        CourseTheme made = themes.addCustom("t", "d", "custom", Set.of(Checker.GOAL_STEWARD), false);
        assertThrows(IllegalArgumentException.class, () -> themes.updateCustom(made.id, null, null,
                Checker.ADVANCEMENT, false));
    }
}
