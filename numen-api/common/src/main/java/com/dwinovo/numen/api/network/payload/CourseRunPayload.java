package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.course.CourseServer;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * Client → Server: 一个主循环 run 在自主固定成就课程下的开始/结束通知。
 * kind = STARTED / DONE / FAILED / HALTED / RESEARCH_FAILED；只有固定成就主题 ACTIVE、已选定目标时客户端才上报。
 * 服务端用它计算完整 run 的停滞计数、在 DONE 后应用待转换或做兜底确认。
 */
public record CourseRunPayload(UUID companion, long requestId, String kind, long themeVisitId, long curriculumRevision)
        implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_run");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeVarLong(requestId);
        buf.writeUtf(kind == null ? "" : kind, 32);
        buf.writeVarLong(themeVisitId);
        buf.writeVarLong(curriculumRevision);
    }

    public static CourseRunPayload read(FriendlyByteBuf buf) {
        return new CourseRunPayload(buf.readUUID(), buf.readVarLong(), buf.readUtf(32), buf.readVarLong(),
                buf.readVarLong());
    }

    public static void handle(CourseRunPayload p, ServerPlayer player) {
        CourseServer.runEventFromClient(p, player);
    }
}
