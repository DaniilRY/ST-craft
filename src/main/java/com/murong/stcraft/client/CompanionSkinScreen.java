package com.murong.stcraft.client;

import com.murong.stcraft.entity.CompanionEntity;
import com.murong.stcraft.entity.Relation;
import com.murong.stcraft.network.ChatStatePayload;
import com.murong.stcraft.network.SetSkinPayload;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class CompanionSkinScreen extends Screen
{
    private final CompanionEntity companion;
    private final Screen parent;
    private final List<String> skins = new ArrayList<>();
    private int index;
    private boolean slim;
    private boolean child;
    private boolean invulnerable;
    private boolean attackMobs;
    private boolean respawn;
    private int affinity;
    private boolean initialized;
    private int pingTimer;
    private SkinDropdown dropdown;
    private RelationSlider relationSlider;

    public CompanionSkinScreen(CompanionEntity companion)
    {
        this(companion, ClientPayloads.getAffinity(companion.getId()), null);
    }

    public CompanionSkinScreen(CompanionEntity companion, int affinity)
    {
        this(companion, affinity, null);
    }

    public CompanionSkinScreen(CompanionEntity companion, int affinity, Screen parent)
    {
        super(Component.translatable("stcraft.settings.title", companion.getName()));
        this.companion = companion;
        this.affinity = Mth.clamp(affinity, Relation.MIN, Relation.MAX);
        this.parent = parent;
    }

    public int entityId() { return companion.getId(); }
    public CompanionChatScreen parentChat() { return parent instanceof CompanionChatScreen cs ? cs : null; }

    public void setAffinity(int value)
    {
        this.affinity = Mth.clamp(value, Relation.MIN, Relation.MAX);
        if (relationSlider != null) relationSlider.sync(this.affinity);
    }

    @Override
    protected void init()
    {
        String previousChosen = initialized && index >= 0 && index < skins.size() ? skins.get(index) : null;
        skins.clear();
        skins.add("");
        skins.addAll(SkinCache.list());
        String current = previousChosen != null ? previousChosen : companion.getSkinSource();
        // если такой же файл есть в вашей папке, выбираем его, а не серверный хеш
        if (SkinCache.isHashed(current)) {
            String local = SkinCache.findLocal(current);
            if (local != null) current = local;
        }
        // скин, заданный на сервере, которого нет в вашей папке: показываем его отдельным пунктом
        if (!current.isEmpty() && !skins.contains(current)) skins.add(1, current);
        index = Math.max(0, skins.indexOf(current));

        if (!initialized) {
            slim = companion.isSlim();
            child = companion.isBaby();
            invulnerable = companion.isFriendlyInvulnerable();
            attackMobs = companion.isAttackingMobs();
            respawn = companion.isRespawnEnabled();
            initialized = true;
        }

        int cx = width / 2;
        int step = height < 256 ? 22 : 24;
        int y0 = height < 256 ? 24 : 28;

        // 1. Список со скинами
        dropdown = new SkinDropdown(font, cx - 100, y0, 200, 20, skins, index,
                s -> s.isEmpty() ? Component.translatable("stcraft.settings.default").getString()
                        : SkinCache.isHashed(s) ? serverSkinName() : SkinCache.displayName(s),
                i -> index = i);
        addRenderableWidget(dropdown);

        // 2. Открыть папку со скинами
        addRenderableWidget(Button.builder(Component.translatable("stcraft.settings.open_folder"),
                        b -> Util.getPlatform().openFile(SkinCache.DIR.toFile()))
                .bounds(cx - 100, y0 + step, 200, 20).build());

        // 3. Тип рук
        addRenderableWidget(CycleButton.booleanBuilder(
                        Component.translatable("stcraft.settings.model.slim"),
                        Component.translatable("stcraft.settings.model.wide"))
                .displayOnlyValue()
                .withInitialValue(slim)
                .create(cx - 100, y0 + step * 2, 200, 20, Component.translatable("stcraft.settings.model"),
                        (btn, v) -> slim = v));

        // 4. Модель ребёнка
        addRenderableWidget(CycleButton.onOffBuilder(child)
                .create(cx - 100, y0 + step * 3, 200, 20, Component.translatable("stcraft.settings.child"),
                        (btn, v) -> child = v));

        // 5. Неуязвимость
        addRenderableWidget(CycleButton.onOffBuilder(invulnerable)
                .create(cx - 100, y0 + step * 4, 200, 20, Component.translatable("stcraft.settings.invulnerable"),
                        (btn, v) -> invulnerable = v));

        // 6. Атаковать мобов
        addRenderableWidget(CycleButton.onOffBuilder(attackMobs)
                .create(cx - 100, y0 + step * 5, 200, 20, Component.translatable("stcraft.settings.attack_mobs"),
                        (btn, v) -> attackMobs = v));

        // 7. Возрождение
        addRenderableWidget(CycleButton.onOffBuilder(respawn)
                .create(cx - 100, y0 + step * 6, 200, 20, Component.translatable("stcraft.settings.respawn"),
                        (btn, v) -> respawn = v));

        // 8. Ползунок отношений для текущего игрока (-10 .. 10)
        relationSlider = new RelationSlider(cx - 100, y0 + step * 7, 200, 20);
        addRenderableWidget(relationSlider);

        // 9. Применить / Отмена
        int applyY = y0 + step * 8 + 4;
        addRenderableWidget(Button.builder(Component.translatable("stcraft.settings.apply"), b -> {
            String chosen = skins.get(index);
            byte[] data = new byte[0];
            Path f = SkinCache.DIR.resolve(chosen).normalize();
            boolean local = !chosen.isEmpty() && !SkinCache.isHashed(chosen)
                    && f.startsWith(SkinCache.DIR) && Files.isRegularFile(f);
            if (local) { // свой файл: отправляем на сервер
                try {
                    data = Files.readAllBytes(f);
                } catch (IOException ex) {
                    data = new byte[0];
                }
                if (data.length == 0 || data.length > SetSkinPayload.MAX_SKIN_BYTES) {
                    minecraft.player.displayClientMessage(Component.translatable("stcraft.settings.skin_rejected"), true);
                    return;
                }
            }
            // вместе со своим файлом шлём его название (в пакете не больше 64 символов)
            String sent = chosen;
            if (local) {
                sent = SkinCache.displayName(chosen);
                if (sent.length() > 64) sent = sent.substring(0, 64);
            }
            PacketDistributor.sendToServer(new SetSkinPayload(
                    companion.getId(), sent, data, slim, child, invulnerable, attackMobs, respawn, affinity));
            ClientPayloads.setAffinityLocal(companion.getId(), affinity);
            if (parent instanceof CompanionChatScreen cs) cs.setAffinity(affinity);
            onClose();
        }).bounds(cx - 100, applyY, 98, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("stcraft.settings.cancel"), b -> onClose()).bounds(cx + 2, applyY, 98, 20).build());

        if (parent instanceof CompanionChatScreen) {
            PacketDistributor.sendToServer(new ChatStatePayload(companion.getId(), true));
        }
    }

    @Override
    public void tick()
    {
        super.tick();
        if (parent instanceof CompanionChatScreen && ++pingTimer >= 20) {
            pingTimer = 0;
            PacketDistributor.sendToServer(new ChatStatePayload(companion.getId(), true));
        }
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void onClose()
    {
        if (minecraft != null) {
            minecraft.setScreen(parent);
        }
    }

    /** Название скина, которого нет в вашей папке. Старая строка остаётся, если сервер названия не знает. */
    private String serverSkinName() {
        String name = companion.getSkinName();
        return name.isEmpty() ? Component.translatable("stcraft.settings.current_skin").getString() : name;
    }

    private void shift(int d) {
        index = Math.floorMod(index + d, skins.size());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick)
    {
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, height < 256 ? 8 : 10, 0xFFFFFF);
    }

    private static double toSlider(int val)
    {
        return (double) (Mth.clamp(val, Relation.MIN, Relation.MAX) - Relation.MIN) / (Relation.MAX - Relation.MIN);
    }

    private static int fromSlider(double v)
    {
        return Mth.clamp((int) Math.round(v * (Relation.MAX - Relation.MIN)) + Relation.MIN, Relation.MIN, Relation.MAX);
    }

    private final class RelationSlider extends AbstractSliderButton
    {
        RelationSlider(int x, int y, int w, int h)
        {
            super(x, y, w, h, Component.empty(), toSlider(affinity));
            updateMessage();
        }

        void sync(int val)
        {
            this.value = toSlider(val);
            updateMessage();
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers)
        {
            if (isFocused() && (keyCode == GLFW.GLFW_KEY_LEFT || keyCode == GLFW.GLFW_KEY_RIGHT)) {
                int next = Mth.clamp(affinity + (keyCode == GLFW.GLFW_KEY_LEFT ? -1 : 1), Relation.MIN, Relation.MAX);
                if (next != affinity) {
                    affinity = next;
                    this.value = toSlider(affinity);
                    updateMessage();
                }
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public void onRelease(double mouseX, double mouseY)
        {
            super.onRelease(mouseX, mouseY);
            this.value = toSlider(affinity);
        }

        @Override
        protected void updateMessage()
        {
            Relation r = Relation.of(affinity);
            Component status = r.title().copy().withStyle(s -> s.withColor(r.color & 0xFFFFFF));
            setMessage(Component.translatable("stcraft.settings.relation", status, affinity));
        }

        @Override
        protected void applyValue()
        {
            affinity = fromSlider(this.value);
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (dropdown != null && dropdown.isOpen()) return dropdown.mouseClicked(mx, my, button);
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (dropdown != null && dropdown.isOpen() && dropdown.mouseScrolled(mx, my, sx, sy)) return true;
        return super.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ESCAPE && dropdown != null && dropdown.isOpen()) {
            dropdown.close();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }
}