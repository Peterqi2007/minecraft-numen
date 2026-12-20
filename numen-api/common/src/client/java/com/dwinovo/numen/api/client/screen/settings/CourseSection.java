package com.dwinovo.numen.api.client.screen.settings;

import com.dwinovo.numen.api.client.agent.ClientCourse;
import com.dwinovo.numen.api.client.seat.ClientSeats;
import com.dwinovo.numen.api.client.ui.NumenStyle;
import com.dwinovo.numen.api.client.ui.RowPlace;
import com.dwinovo.numen.api.client.ui.NumenTheme;
import com.dwinovo.numen.api.client.ui.frame.Frame;
import com.dwinovo.numen.api.client.ui.mc.McTextInput;
import com.dwinovo.numen.api.client.ui.part.PageKit;
import com.dwinovo.numen.api.client.ui.part.Scroller;
import com.dwinovo.numen.api.client.ui.widget.TextField;
import com.dwinovo.numen.api.client.ui.widget.UiRoot;
import com.dwinovo.numen.api.course.GuidanceDesk;
import com.dwinovo.numen.api.mind.LoopHost;
import com.dwinovo.numen.api.network.payload.CourseAdminResultPayload;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;

import java.util.UUID;

/**
 * 课程与自主模式分区：查看当前主题/里程碑/模式；查看、新增、编辑、删除主题与切换检查方式；
 * 自主模式未退出（autonomous=true）时客户端与服务端都拒绝编辑；同时展示并允许取消主人未投递的 guidance。
 */
final class CourseSection extends SectionPage {

    private final UiRoot ui = new UiRoot();
    private final Scroller scroller = new Scroller();
    private final TextField nameField = ui.add(new TextField("", v -> {}));
    private final TextField descField = ui.add(new TextField("", v -> {}));
    private JsonObject data;
    private String error = "";
    private String editingId = "";
    private String notice = "";
    private long lastAsk;

    CourseSection(Host host) {
        super(host);
        Minecraft mc = Minecraft.getInstance();
        ui.setClipboard(() -> mc.keyboardHandler.getClipboard(), s -> mc.keyboardHandler.setClipboard(s));
        ui.setInputFactory(McTextInput.factory());
    }

    @Override String title() { return I18n.get("numen.settings.nav.course"); }

    @Override void entered() {
        editingId = "";
        nameField.setValue("");
        descField.setValue("");
        refresh();
    }

    @Override protected void build() {}

    private UUID companion() { return host.uuid(); }

    private void refresh() {
        UUID her = companion();
        if (her == null) {
            return;
        }
        ClientCourse.request(her, "state", new JsonObject(), this::apply);
    }

    private void apply(CourseAdminResultPayload p) {
        if (!p.ok()) {
            error = p.error();
            return;
        }
        error = "";
        try {
            data = JsonParser.parseString(p.json()).getAsJsonObject();
        } catch (RuntimeException e) {
            error = "invalid course data";
        }
    }

    private void send(String op, JsonObject body) {
        UUID her = companion();
        if (her == null) {
            return;
        }
        ClientCourse.request(her, op, body, this::apply);
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static int num(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsInt() : 0;
    }

    @Override protected void drawContent(Frame f, NumenTheme.Colors c, int mouseX, int mouseY) {
        long now = clock();
        if (now - lastAsk > 3_000) {
            lastAsk = now;
            refresh();
        }
        int gx = bodyX(), gw = bodyW();
        int cy = scroll(f, scroller, bodyBottom());
        if (error != null && !error.isBlank()) {
            cy += PageKit.paragraph(f, gx + 1, cy, gw - 2, error, c.danger()) + 4;
        }
        if (!notice.isBlank()) {
            cy += PageKit.paragraph(f, gx + 1, cy, gw - 2, notice, c.success()) + 4;
        }
        if (data == null) {
            PageKit.paragraph(f, gx + 1, cy, gw - 2, "Loading...", f.pal().text2());
            scroller.end(f, cy + 10);
            return;
        }
        boolean editable = data.has("editable") && data.get("editable").getAsBoolean();
        String mode = str(data, "mode");
        String themeId = str(data, "themeId");
        String milestone = str(data, "currentMilestoneId");
        String status = I18n.get("numen.course.status", mode, themeId.isBlank() ? "(none)" : themeId,
                milestone.isBlank() ? "(none)" : milestone);
        cy += PageKit.paragraph(f, gx + 1, cy, gw - 2, status, f.pal().text()) + 4;
        if (!themeId.isBlank() && "ADVANCEMENT".equals(str(data, "checker"))) {
            String progress = I18n.get("numen.course.progress", num(data, "themeScore"),
                    num(data, "effectiveThreshold"), num(data, "remainingScore"));
            cy += PageKit.paragraph(f, gx + 1, cy, gw - 2, progress, f.pal().text2()) + 4;
            int stagnant = num(data, "stagnantRuns");
            if (stagnant > 0) {
                cy += PageKit.paragraph(f, gx + 1, cy, gw - 2,
                        I18n.get("numen.course.stagnant", stagnant), c.warning()) + 4;
            }
            if (data.has("failedMilestones") && data.get("failedMilestones").isJsonArray()
                    && !data.getAsJsonArray("failedMilestones").isEmpty()) {
                java.util.List<String> failed = new java.util.ArrayList<>();
                for (JsonElement e : data.getAsJsonArray("failedMilestones")) {
                    failed.add(e.getAsString());
                }
                cy += PageKit.paragraph(f, gx + 1, cy, gw - 2,
                        I18n.get("numen.course.failed", String.join(", ", failed)), c.warning()) + 4;
            }
            if (data.has("pendingSelection") && data.get("pendingSelection").isJsonObject()) {
                JsonObject selection = data.getAsJsonObject("pendingSelection");
                int count = selection.has("candidates") && selection.get("candidates").isJsonArray()
                        ? selection.getAsJsonArray("candidates").size() : 0;
                cy += PageKit.paragraph(f, gx + 1, cy, gw - 2,
                        I18n.get("numen.course.selecting", count), f.pal().text2()) + 4;
            }
        }
        if (!editable) {
            cy += PageKit.paragraph(f, gx + 1, cy, gw - 2, I18n.get("numen.course.locked"), c.warning()) + 4;
        }
        // 自主模式的启停/暂停/继续/退出入口（不需要 Node 语言脑或命令）。
        UUID herNow = companion();
        if (herNow != null) {
            int bx = gx + PageKit.ROW_PAD_X;
            int by = cy + (PageKit.ROW_H - 16) / 2;
            String modeNow = str(data, "mode");
            if ("DISABLED".equals(modeNow)) {
                String label = I18n.get("numen.course.start");
                int bw = f.surface().textWidth(label) + 14;
                PageKit.primary(f, "course:auto:on", bx, by, bw, 16, label, true,
                        () -> ClientCourse.autonomous(herNow, "on"));
                bx += bw + 4;
            } else {
                if ("ACTIVE".equals(modeNow)) {
                    String pause = I18n.get("numen.course.pause");
                    int pw = f.surface().textWidth(pause) + 14;
                    PageKit.button(f, "course:auto:pause", bx, by, pw, 16, null, pause,
                            () -> ClientCourse.autonomous(herNow, "pause"));
                    bx += pw + 4;
                    String stop = I18n.get("numen.course.stop");
                    int sw2 = f.surface().textWidth(stop) + 14;
                    PageKit.button(f, "course:auto:stop", bx, by, sw2, 16, null, stop,
                            () -> ClientCourse.autonomous(herNow, "stop"));
                    bx += sw2 + 4;
                } else {
                    String resume = I18n.get("numen.course.resume");
                    int rw = f.surface().textWidth(resume) + 14;
                    PageKit.primary(f, "course:auto:resume", bx, by, rw, 16, resume, true,
                            () -> ClientCourse.autonomous(herNow, "resume"));
                    bx += rw + 4;
                }
                String exit = I18n.get("numen.course.exit");
                int ew = f.surface().textWidth(exit) + 14;
                PageKit.button(f, "course:auto:off", bx, by, ew, 16, null, exit,
                        () -> ClientCourse.autonomous(herNow, "off"));
            }
            cy += PageKit.ROW_H + 2;
        }

        cy += PageKit.groupTitle(f, gx, cy, I18n.get("numen.course.themes"));
        int top = cy;
        JsonArray themes = data.has("themes") && data.get("themes").isJsonArray()
                ? data.getAsJsonArray("themes") : new JsonArray();
        for (JsonElement el : themes) {
            if (!el.isJsonObject()) continue;
            JsonObject theme = el.getAsJsonObject();
            String id = str(theme, "id");
            // 专用服没有模组的语言资源，advancement 主题标题/简介会以翻译键传来；展示时用客户端语言解析。
            String name = localizable(str(theme, "name"));
            String desc = localizable(str(theme, "description"));
            boolean builtIn = theme.has("builtIn") && theme.get("builtIn").getAsBoolean();
            String checkers = "";
            if (theme.has("checkers") && theme.get("checkers").isJsonArray()) {
                StringBuilder cb = new StringBuilder();
                for (JsonElement ce : theme.getAsJsonArray("checkers")) {
                    if (cb.length() > 0) cb.append('/');
                    cb.append(ce.getAsString());
                }
                checkers = cb.toString();
            }
            String label = name + (builtIn ? " [" + I18n.get("numen.course.builtin") + "]"
                    : " [" + I18n.get("numen.course.custom") + "]");
            String sub = desc + (checkers.isBlank() ? "" : " · " + checkers);
            int rowY = cy;
            int right = gx + gw - PageKit.ROW_PAD_X;
            boolean selected = id.equals(themeId);
            int reserve = 0;
            if (editable) {
                reserve += smallButtonWidth(f, I18n.get("numen.course.use")) + 4;
                if (themeAllows(theme, "ADVANCEMENT") && themeAllows(theme, "GOAL_STEWARD")) {
                    reserve += smallButtonWidth(f, I18n.get("numen.course.switch_checker")) + 4;
                }
                if (!builtIn) {
                    reserve += smallButtonWidth(f, I18n.get("numen.course.delete")) + 4;
                    reserve += smallButtonWidth(f, I18n.get("numen.course.save")) + 4;
                }
            }
            cy += PageKit.row(f, gx, cy, gw, (selected ? "* " : "") + label, sub,
                    reserve, RowPlace.MIDDLE);
            if (editable) {
                int bx = right;
                int bw = PageKit.smallButton(f, "course:use:" + id, bx, rowY, PageKit.ROW_H,
                        I18n.get("numen.course.use"), () -> {
                            JsonObject body = new JsonObject();
                            body.addProperty("themeId", id);
                            body.addProperty("checker", themeAllows(theme, str(data, "checker"))
                                    ? str(data, "checker") : firstChecker(theme));
                            send("selectTheme", body);
                            notice = "theme selected";
                        });
                bx -= bw + 4;
                if (!builtIn) {
                    int delW = PageKit.smallButton(f, "course:del:" + id, bx, rowY, PageKit.ROW_H,
                            I18n.get("numen.course.delete"), () -> {
                                JsonObject body = new JsonObject();
                                body.addProperty("id", id);
                                send("deleteTheme", body);
                            });
                    bx -= delW + 4;
                    PageKit.smallButton(f, "course:edit:" + id, bx, rowY, PageKit.ROW_H,
                            I18n.get("numen.course.save"), () -> {
                                editingId = id;
                                nameField.setValue(name);
                                descField.setValue(desc);
                            });
                    bx -= smallButtonWidth(f, I18n.get("numen.course.save")) + 4;
                }
                if (themeAllows(theme, "ADVANCEMENT") && themeAllows(theme, "GOAL_STEWARD")) {
                    PageKit.smallButton(f, "course:checker:" + id, bx, rowY, PageKit.ROW_H,
                            I18n.get("numen.course.switch_checker"), () -> {
                                String currentChecker = str(data, "checker");
                                String next = "ADVANCEMENT".equals(currentChecker) ? "GOAL_STEWARD" : "ADVANCEMENT";
                                JsonObject body = new JsonObject();
                                body.addProperty("themeId", id);
                                body.addProperty("checker", next);
                                send("selectTheme", body);
                                notice = "checker switched";
                            });
                }
            }
        }
        PageKit.groupFrame(f, gx, top, gw, cy - top);

        if (editable) {
            cy += PageKit.GROUP_GAP;
            top = cy;
            int right = gx + gw - PageKit.ROW_PAD_X;
            int fieldW = Math.min(180, Math.max(80, gw - 120));
            cy += PageKit.row(f, gx, cy, gw, I18n.get("numen.course.name"), null, fieldW, RowPlace.FIRST);
            int nameY = cy - PageKit.ROW_H;
            nameField.setBounds(right - fieldW, NumenStyle.centerIn(nameY, PageKit.ROW_H, NumenStyle.CONTROL_H),
                    fieldW, NumenStyle.CONTROL_H);
            cy += PageKit.row(f, gx, cy, gw, I18n.get("numen.course.description"), null, fieldW, RowPlace.MIDDLE);
            int descY = cy - PageKit.ROW_H;
            descField.setBounds(right - fieldW, NumenStyle.centerIn(descY, PageKit.ROW_H, NumenStyle.CONTROL_H),
                    fieldW, NumenStyle.CONTROL_H);
            int saveY = cy;
            cy += PageKit.row(f, gx, cy, gw, null, null, 0, RowPlace.LAST);
            String saveLabel = editingId.isBlank() ? I18n.get("numen.course.add") : I18n.get("numen.course.save");
            int sw = f.surface().textWidth(saveLabel) + 14;
            PageKit.primary(f, "course:save", right - sw, saveY + (PageKit.ROW_H - 16) / 2, sw, 16, saveLabel, true, () -> {
                String name = nameField.value().strip();
                if (name.isBlank()) {
                    error = "theme name is required";
                    return;
                }
                JsonObject body = new JsonObject();
                if (editingId.isBlank()) {
                    body.addProperty("name", name);
                    body.addProperty("description", descField.value());
                    body.addProperty("source", "custom");
                    JsonArray cs = new JsonArray();
                    cs.add("GOAL_STEWARD");
                    body.add("checkers", cs);
                    send("addTheme", body);
                    notice = "theme added";
                } else {
                    body.addProperty("id", editingId);
                    body.addProperty("name", name);
                    body.addProperty("description", descField.value());
                    send("updateTheme", body);
                    notice = "theme updated";
                }
                editingId = "";
                nameField.setValue("");
                descField.setValue("");
            });
            PageKit.groupFrame(f, gx, top, gw, cy - top);
            ui.renderContent(f.surface(), c, mouseX, mouseY, now);
        }

        UUID her = companion();
        LoopHost brain = her == null ? null : ClientSeats.brain(her);
        if (brain != null) {
            cy += PageKit.GROUP_GAP;
            cy += PageKit.groupTitle(f, gx, cy, I18n.get("numen.course.guidance"));
            var items = brain.guidanceItems();
            if (items.isEmpty()) {
                cy += PageKit.paragraph(f, gx + 1, cy, gw - 2, I18n.get("numen.course.guidance_none"),
                        f.pal().text3());
            } else {
                int gtop = cy;
                for (GuidanceDesk.Item item : items) {
                    int rowY = cy;
                    int right = gx + gw - PageKit.ROW_PAD_X;
                    cy += PageKit.row(f, gx, cy, gw, item.text, item.status.name(), 60, RowPlace.MIDDLE);
                    PageKit.smallButton(f, "course:gcancel:" + item.id, right, rowY, PageKit.ROW_H,
                            I18n.get("numen.course.cancel"), () -> brain.cancelGuidance(item.id));
                }
                PageKit.groupFrame(f, gx, gtop, gw, cy - gtop);
            }
        }
        scroller.end(f, cy + 10);
    }

    private static boolean themeAllows(JsonObject theme, String checker) {
        if (theme.has("checkers") && theme.get("checkers").isJsonArray()) {
            for (JsonElement e : theme.getAsJsonArray("checkers")) {
                if (e.getAsString().equalsIgnoreCase(checker)) return true;
            }
        }
        return false;
    }

    /** 主题名/简介如果是当前客户端认识的翻译键(尤其模组 advancement),就地翻译;普通自定义文字原样返回。 */
    private static String localizable(String text) {
        return text != null && I18n.exists(text) ? I18n.get(text) : text;
    }

    private static int smallButtonWidth(Frame f, String label) {
        return f.surface().textWidth(label) + 14;
    }

    private static String firstChecker(JsonObject theme) {
        if (theme.has("checkers") && theme.get("checkers").isJsonArray()
                && !theme.getAsJsonArray("checkers").isEmpty()) {
            return theme.getAsJsonArray("checkers").get(0).getAsString();
        }
        return "GOAL_STEWARD";
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        return built() && ui.mouseClicked(mx, my, button);
    }

    @Override public boolean keyPressed(int keyCode, int modifiers) {
        return built() && ui.keyPressed(keyCode, modifiers);
    }

    @Override public boolean charTyped(char ch) {
        return built() && ui.charTyped(ch);
    }
}
