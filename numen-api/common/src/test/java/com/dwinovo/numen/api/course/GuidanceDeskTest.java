package com.dwinovo.numen.api.course;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GuidanceDeskTest {

    @Test
    void offersUpToCapacityAndRejectsTheFifthWithoutTruncating() {
        GuidanceDesk desk = new GuidanceDesk();
        for (int i = 0; i < 4; i++) {
            assertTrue(desk.offer("go " + i, i).accepted());
        }
        GuidanceDesk.Offer fifth = desk.offer("go 4", 4);
        assertFalse(fifth.accepted());
        assertTrue(fifth.reason().contains("too many"));
        assertEquals(4, desk.items().size());
    }

    @Test
    void rejectsOversizedItemAndMergedLimit() {
        GuidanceDesk desk = new GuidanceDesk(4, 10, 15);
        assertFalse(desk.offer("x".repeat(11), 0).accepted());
        assertTrue(desk.offer("12345678", 0).accepted());
        assertTrue(desk.offer("123456", 1).accepted());
        GuidanceDesk.Offer third = desk.offer("123456", 2);
        assertFalse(third.accepted(), "merged text would exceed 3000/15");
    }

    @Test
    void deliveryMovesOutOnlyAfterTheModelRequestWasSent() {
        GuidanceDesk desk = new GuidanceDesk();
        desk.offer("first", 0);
        desk.offer("second", 1);
        String taken = desk.takeForModel();
        assertTrue(taken.contains("first") && taken.contains("second"));
        assertEquals(2, desk.items().size(), "taken but not delivered stays pending");
        desk.delivered(taken);
        assertTrue(desk.items().isEmpty());
    }

    @Test
    void closingClearsUnsentAndRejectsNewGuidance() {
        GuidanceDesk desk = new GuidanceDesk();
        desk.offer("queued", 0);
        desk.beginClosing();
        assertTrue(desk.items().isEmpty());
        assertFalse(desk.offer("late", 1).accepted());
        assertTrue(desk.offer("late", 1).reason().contains("closing"));
    }

    @Test
    void suspensionHoldsAndResumesTheSameQueue() {
        GuidanceDesk desk = new GuidanceDesk();
        desk.offer("keep me", 0);
        desk.suspend();
        assertEquals("", desk.takeForModel(), "nothing is injected while paused/stopped");
        assertFalse(desk.offer("new", 1).accepted() == false,
                "offers during suspension are queued as WAITING_RECOVERY, not lost");
        desk.resume();
        assertTrue(desk.takeForModel().contains("keep me"));
    }

    @Test
    void ownerCanCancelOnlyUndeliveredGuidance() {
        GuidanceDesk desk = new GuidanceDesk();
        long id = desk.offer("cancel me", 0).id();
        assertTrue(desk.cancel(id));
        assertFalse(desk.cancel(id));
    }
}
