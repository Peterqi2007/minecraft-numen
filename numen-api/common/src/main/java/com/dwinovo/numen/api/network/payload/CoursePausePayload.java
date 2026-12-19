package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.course.CourseServer;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Client → Server: 主人客户端报告课程需要暂停（研究运行级失败、收尾失败、保存错误等），保留状态等待显式恢复。 */
public record CoursePausePayload(UUID companion, String reason) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_pause");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeUtf(reason == null ? "" : reason, 1024);
    }

    public static CoursePausePayload read(FriendlyByteBuf buf) {
        return new CoursePausePayload(buf.readUUID(), buf.readUtf(1024));
    }

    public static void handle(CoursePausePayload p, ServerPlayer player) {
        CourseServer.pauseFromClient(p, player);
    }
}
