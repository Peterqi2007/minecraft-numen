package com.dwinovo.numen.api.permission;

import com.dwinovo.numen.permission.Verb;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 自主模式自动同意策略：只有经逐项评审并明确登记的“世界动作类型”白名单可以在不打扰主人的情况下自动允许。
 * 权限设置、扩权与未知类型一律不自动批准；命令类型也不在白名单内。
 */
public final class AutonomousConsent {

    /** 经过逐项评审的世界动作白名单。 */
    public static final Set<Verb> WORLD_ACTIONS = Set.copyOf(EnumSet.of(
            Verb.BREAK, Verb.PLACE, Verb.USE_BLOCK, Verb.ATTACK,
            Verb.USE_ENTITY, Verb.DROP, Verb.USE_ITEM));

    private AutonomousConsent() {}

    /** 这一整批征询是否都落在自动允许的白名单里。 */
    public static boolean autoAllowable(List<ConsentItem> items) {
        if (items == null || items.isEmpty()) {
            return false;
        }
        for (ConsentItem item : items) {
            if (item.isSettingsEdit() || item.key().isEmpty() || !WORLD_ACTIONS.contains(item.kind())) {
                return false;
            }
        }
        return true;
    }
}
