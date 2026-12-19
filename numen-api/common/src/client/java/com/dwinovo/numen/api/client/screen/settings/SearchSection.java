package com.dwinovo.numen.api.client.screen.settings;

import com.dwinovo.numen.api.client.ui.NumenStyle;
import com.dwinovo.numen.api.client.ui.RowPlace;
import com.dwinovo.numen.api.client.ui.NumenTheme;
import com.dwinovo.numen.api.client.ui.frame.Frame;
import com.dwinovo.numen.api.client.ui.mc.McTextInput;
import com.dwinovo.numen.api.client.ui.part.PageKit;
import com.dwinovo.numen.api.client.ui.widget.TextField;
import com.dwinovo.numen.api.client.ui.widget.UiRoot;
import com.dwinovo.numen.api.course.ResearchService;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 联网搜索 provider 配置（客户端）：provider、cx、预算与密钥；密钥只写入本机 keys 目录，不发给服务端。 */
final class SearchSection extends SectionPage {

    private final UiRoot ui = new UiRoot();
    private final TextField providerField = ui.add(new TextField("", v -> {}));
    private final TextField cxField = ui.add(new TextField("", v -> {}));
    private final TextField maxField = ui.add(new TextField("2", v -> {}).numeric());
    private final TextField keyField = ui.add(new TextField("", v -> {}).masked(true));
    private String status = "";
    private boolean loaded;

    SearchSection(Host host) {
        super(host);
        Minecraft mc = Minecraft.getInstance();
        ui.setClipboard(() -> mc.keyboardHandler.getClipboard(), s -> mc.keyboardHandler.setClipboard(s));
        ui.setInputFactory(McTextInput.factory());
    }

    @Override String title() { return I18n.get("numen.settings.nav.search"); }

    @Override void entered() { load(); }

    @Override protected void build() {}

    private void load() {
        try {
            var file = ResearchService.configFile();
            if (!Files.exists(file)) {
                status = I18n.get("numen.search.not_configured");
                loaded = true;
                return;
            }
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            String provider = o.has("provider") ? o.get("provider").getAsString() : "";
            providerField.setValue(provider);
            cxField.setValue(o.has("cx") ? o.get("cx").getAsString() : "");
            maxField.setValue(o.has("maxSearches") ? o.get("maxSearches").getAsString() : "2");
            var keyPath = ResearchService.keyFile(provider);
            keyField.setValue(Files.exists(keyPath) ? Files.readString(keyPath, StandardCharsets.UTF_8).strip() : "");
            status = ResearchService.available() ? "configured" : "key missing";
        } catch (Exception e) {
            status = "could not read search.json: " + e.getMessage();
        }
        loaded = true;
    }

    @Override protected void drawContent(Frame f, NumenTheme.Colors c, int mouseX, int mouseY) {
        if (!loaded) load();
        int gx = bodyX(), gw = bodyW(), cy = contentTop();
        int right = gx + gw - PageKit.ROW_PAD_X;
        int fieldW = Math.min(170, Math.max(90, gw - 130));
        cy += PageKit.paragraph(f, gx + 1, cy, gw - 2, I18n.get("numen.search.about"), f.pal().text2()) + 4;
        int top = cy;
        cy += fieldRow(f, gx, cy, gw, I18n.get("numen.search.provider"), providerField, right, fieldW);
        cy += fieldRow(f, gx, cy, gw, "cx", cxField, right, fieldW);
        cy += fieldRow(f, gx, cy, gw, I18n.get("numen.search.max"), maxField, right, Math.min(60, fieldW));
        cy += fieldRow(f, gx, cy, gw, I18n.get("numen.search.key"), keyField, right, fieldW);
        int btnsY = cy;
        cy += PageKit.row(f, gx, cy, gw, null, null, 0, RowPlace.LAST);
        String save = I18n.get("numen.course.save");
        String test = I18n.get("numen.search.test");
        int sw = f.surface().textWidth(save) + 14;
        int tw = f.surface().textWidth(test) + 14;
        PageKit.primary(f, "search:save", right - tw - 4 - sw, btnsY + (PageKit.ROW_H - 16) / 2, sw, 16, save, true, () -> {
            try {
                ResearchService.saveConfig(providerField.value(), cxField.value(),
                        Math.max(1, Math.min(4, maxField.intValue(2))), keyField.value());
                status = ResearchService.available() ? "saved; provider configured" : "saved; key still missing";
            } catch (Exception e) {
                status = "save failed: " + e.getMessage();
            }
        });
        PageKit.button(f, "search:test", right - tw, btnsY + (PageKit.ROW_H - 16) / 2, tw, 16, null, test, () -> {
            status = "checking...";
            ResearchService.healthCheck(text -> Minecraft.getInstance().execute(() -> status = text));
        });
        PageKit.groupFrame(f, gx, top, gw, cy - top);
        cy += 6;
        cy += PageKit.paragraph(f, gx + 1, cy, gw - 2, status, f.pal().text2());
        ui.renderContent(f.surface(), c, mouseX, mouseY, clock());
    }

    private static int fieldRow(Frame f, int gx, int cy, int gw, String label, TextField field, int right, int fw) {
        int h = PageKit.row(f, gx, cy, gw, label, null, fw, RowPlace.MIDDLE);
        field.setBounds(right - fw, NumenStyle.centerIn(cy, h, NumenStyle.CONTROL_H), fw, NumenStyle.CONTROL_H);
        return h;
    }

    @Override public boolean mouseClicked(double mx, double my, int button) { return built() && ui.mouseClicked(mx, my, button); }
    @Override public boolean keyPressed(int keyCode, int modifiers) { return built() && ui.keyPressed(keyCode, modifiers); }
    @Override public boolean charTyped(char ch) { return built() && ui.charTyped(ch); }
}
