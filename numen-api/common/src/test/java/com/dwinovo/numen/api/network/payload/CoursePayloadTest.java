package com.dwinovo.numen.api.network.payload;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoursePayloadTest {

    private static final UUID HER = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    private static <T> T roundTrip(T payload, java.util.function.BiConsumer<T, FriendlyByteBuf> write,
                                   java.util.function.Function<FriendlyByteBuf, T> read) {
        FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
        write.accept(payload, out);
        FriendlyByteBuf in = new FriendlyByteBuf(out.copy());
        return read.apply(in);
    }

    @Test
    void courseStatePayloadCarriesCycleStateFailedMarksAndThePendingSelection() {
        String selection = "{\"selectionId\":\"sel-1\"}";
        CourseStatePayload p = new CourseStatePayload(HER, "w", "ACTIVE", "a:root", "ADVANCEMENT", "a:task1",
                7L, true, "<course/>", 2, 3, "session-1", 4L, 9, 15, 12, List.of("a:goal1", "a:goal2"), 6, selection);
        CourseStatePayload back = roundTrip(p, (x, b) -> x.write(b), CourseStatePayload::read);
        assertEquals(p, back);
        assertEquals(List.of("a:goal1", "a:goal2"), back.failedMilestones());
        assertEquals(selection, back.selectionJson());
        assertEquals(4L, back.themeVisitId());
        assertEquals(9, back.themeScore());
        assertEquals(15, back.effectiveThreshold());
        assertEquals(12, back.remainingScore());
        assertEquals(6, back.stagnantRuns());
    }

    @Test
    void oldCourseStateConstructorsStillDecodeWithEmptyCycleState() {
        CourseStatePayload p = new CourseStatePayload(HER, "w", "DISABLED", "", "ADVANCEMENT", "", 1L, false,
                "", 0, 0);
        CourseStatePayload back = roundTrip(p, (x, b) -> x.write(b), CourseStatePayload::read);
        assertEquals(p, back);
        assertTrue(back.failedMilestones().isEmpty());
        assertEquals("", back.selectionJson());
        assertEquals(0L, back.themeVisitId());
        assertEquals(0, back.themeScore());
    }

    @Test
    void runAndSelectionPayloadsRoundTrip() {
        CourseRunPayload run = new CourseRunPayload(HER, 42L, "DONE", 3L, 9L);
        assertEquals(run, roundTrip(run, (x, b) -> x.write(b), CourseRunPayload::read));
        CourseRunResultPayload result = new CourseRunResultPayload(HER, 42L, "SELECTING", "waiting");
        assertEquals(result, roundTrip(result, (x, b) -> x.write(b), CourseRunResultPayload::read));
        CourseSelectMilestonePayload select = new CourseSelectMilestonePayload(HER, 7L, "sel-1", "a:task1", 6L);
        assertEquals(select, roundTrip(select, (x, b) -> x.write(b), CourseSelectMilestonePayload::read));
        CourseSelectResultPayload selectResult = new CourseSelectResultPayload(HER, 7L, "sel-1", "OK", "selected",
                "a:task1", 7L, false, "<course/>");
        assertEquals(selectResult, roundTrip(selectResult, (x, b) -> x.write(b), CourseSelectResultPayload::read));
    }
}
