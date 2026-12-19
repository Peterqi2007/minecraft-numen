package com.dwinovo.numen.api.permission;

import com.dwinovo.numen.permission.Verb;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AutonomousConsentTest {

    private static ConsentItem item(Verb kind, String key) {
        return new ConsentItem(kind, null, ConsentItem.NO_ENTITY, "oak_log", null, Component.literal("oak log"),
                key, "belongs to the owner", Component.literal("owner"), 1);
    }

    @Test
    void worldActionsWithRealKeysAreAutoAllowable() {
        assertTrue(AutonomousConsent.autoAllowable(List.of(item(Verb.BREAK, "minecraft:oak_log"),
                item(Verb.PLACE, "minecraft:oak_log"))));
    }

    @Test
    void permissionChangesCommandsAndUnknownItemsAreNeverAutoAllowed() {
        assertFalse(AutonomousConsent.autoAllowable(List.of(
                ConsentItem.settingsEdit(Verb.BREAK, "tier change to allow", Component.literal("allow")))));
        assertFalse(AutonomousConsent.autoAllowable(List.of(item(Verb.COMMAND, "/setblock"))));
        assertFalse(AutonomousConsent.autoAllowable(List.of(item(Verb.BREAK, ""))));
    }
}
