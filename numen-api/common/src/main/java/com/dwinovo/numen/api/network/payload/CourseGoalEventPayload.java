package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.course.CourseServer;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Client → Server: 开放主题的 GoalSteward 结构化结果与 Goal 生命周期事件（计数/换题/新 Goal）。 */
public record CourseGoalEventPayload(UUID companion, String kind, long sequence, String objective, long goalGeneration)
        implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_goal_event");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeUtf(kind == null ? "" : kind, 32);
        buf.writeVarLong(sequence);
        buf.writeUtf(objective == null ? "" : objective, 4000);
        buf.writeVarLong(goalGeneration);
    }

    public static CourseGoalEventPayload read(FriendlyByteBuf buf) {
        return new CourseGoalEventPayload(buf.readUUID(), buf.readUtf(32), buf.readVarLong(), buf.readUtf(4000),
                buf.readVarLong());
    }

    public static void handle(CourseGoalEventPayload p, ServerPlayer player) {
        CourseServer.goalEventFromClient(p, player);
    }
}
