package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.store.Atomic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FileCourseStoreTest {

    @TempDir
    Path temp;

    @Test
    void savesAndLoadsAStateUnderTheP3CoursesDirectory() throws Exception {
        UUID companion = UUID.randomUUID();
        FileCourseStore store = new FileCourseStore(temp);
        CourseState state = CourseState.fresh("world-1", companion);
        state.themeId = "minecraft:story/root";
        state.currentMilestoneId = "minecraft:story/iron_tools";
        state.curriculumRevision = 7;
        state.lastConfirmedReview = new CourseState.LastConfirmedReview();
        state.lastConfirmedReview.advancementId = "minecraft:story/smelt_iron";
        state.lastConfirmedReview.revision = 6;
        assertTrue(store.save(state).join());
        assertTrue(Files.exists(temp.resolve("p3").resolve("courses").resolve(companion + ".json")));
        Optional<CourseState> loaded = store.load("world-1", companion).join();
        assertTrue(loaded.isPresent());
        assertEquals("minecraft:story/root", loaded.get().themeId);
        assertEquals("minecraft:story/iron_tools", loaded.get().currentMilestoneId);
        assertEquals(7, loaded.get().curriculumRevision);
        assertEquals("minecraft:story/smelt_iron", loaded.get().lastConfirmedReview.advancementId);
        assertTrue(loaded.get().hasConfirmedReview("minecraft:story/smelt_iron", 6));
        assertFalse(loaded.get().hasConfirmedReview("minecraft:story/smelt_iron", 7));
    }

    @Test
    void aStateFromAnotherWorldIsNotAccepted() {
        UUID companion = UUID.randomUUID();
        FileCourseStore store = new FileCourseStore(temp);
        CourseState state = CourseState.fresh("world-a", companion);
        store.save(state).join();
        assertTrue(store.load("world-b", companion).join().isEmpty());
    }

    @Test
    void savingIntoAnUnwritablePathReportsFailureWithoutDestroyingOldData() throws Exception {
        UUID companion = UUID.randomUUID();
        Path blocker = temp.resolve("blocked");
        Files.writeString(blocker, "not a directory", StandardCharsets.UTF_8);
        FileCourseStore store = new FileCourseStore(blocker);
        CourseState state = CourseState.fresh("w", companion);
        assertFalse(store.save(state).join());
    }

    @Test
    void schemaVersionIsWritten() throws Exception {
        UUID companion = UUID.randomUUID();
        FileCourseStore store = new FileCourseStore(temp);
        store.save(CourseState.fresh("w", companion)).join();
        String text = Files.readString(store.fileOf(companion));
        assertTrue(text.contains("\"schemaVersion\": 2"), text);
    }

    @Test
    void aVersionOneCourseFileIsDiscardedNotMigrated() throws Exception {
        UUID companion = UUID.randomUUID();
        FileCourseStore store = new FileCourseStore(temp);
        Path file = store.fileOf(companion);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"schemaVersion\":1,\"worldKey\":\"w\",\"companionUuid\":\"" + companion
                + "\",\"mode\":\"ACTIVE\",\"themeId\":\"minecraft:story/root\",\"currentMilestoneId\":\"x\"}",
                StandardCharsets.UTF_8);
        assertTrue(store.load("w", companion).join().isEmpty(), "old progress is not loaded");
        assertFalse(Files.exists(file), "the old file is deleted instead of being migrated");
        // 之后保存的是全新的空课程（DISABLED、无主题、无审核状态）
        store.save(CourseState.fresh("w", companion)).join();
        CourseState fresh = store.load("w", companion).join().orElseThrow();
        assertEquals(CourseMode.DISABLED, fresh.mode);
        assertEquals("", fresh.themeId);
        assertEquals("", fresh.currentMilestoneId);
        assertNull(fresh.lastConfirmedReview);
        assertEquals(0, fresh.themeScore);
        assertEquals(0, fresh.themeVisitId);
        assertTrue(fresh.failedMilestones.isEmpty());
    }

    @Test
    void aMissingSchemaVersionIsTreatedAsOldAndDiscarded() throws Exception {
        UUID companion = UUID.randomUUID();
        FileCourseStore store = new FileCourseStore(temp);
        Path file = store.fileOf(companion);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"worldKey\":\"w\",\"companionUuid\":\"" + companion + "\"}",
                StandardCharsets.UTF_8);
        assertTrue(store.load("w", companion).join().isEmpty());
        assertFalse(Files.exists(file));
    }

    @Test
    void aFutureSchemaVersionIsRefusedAndNeverOverwritten() throws Exception {
        UUID companion = UUID.randomUUID();
        FileCourseStore store = new FileCourseStore(temp);
        Path file = store.fileOf(companion);
        Files.createDirectories(file.getParent());
        String future = "{\"schemaVersion\":99,\"worldKey\":\"w\",\"companionUuid\":\"" + companion
                + "\",\"mode\":\"ACTIVE\",\"themeId\":\"future:theme\"}";
        Files.writeString(file, future, StandardCharsets.UTF_8);
        assertTrue(store.load("w", companion).join().isEmpty());
        assertEquals(future, Files.readString(file, StandardCharsets.UTF_8), "the newer file is left untouched");
        assertFalse(store.save(CourseState.fresh("w", companion)).join(),
                "a refused newer course file is never overwritten");
        assertEquals(future, Files.readString(file, StandardCharsets.UTF_8));
    }
}
