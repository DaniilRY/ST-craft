package com.murong.stcraft.client;

import com.murong.stcraft.Tuning;
import com.murong.stcraft.network.*;
import com.murong.stcraft.tavern.MentionParser;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Окно группового чата (открывается через /group chat), выполненное по аналогии с CompanionChatScreen.
 */
public class GroupChatScreen extends Screen
{
    private static final int PAD = 10, GAP = 6;

    private record Block(List<FormattedCharSequence> lines) {}

    private final String groupName;
    private final String userName;
    private final List<GroupMemberInfo> members;
    private final List<GroupChatLine> lines;
    private final List<Block> blocks = new ArrayList<>();

    private boolean radioMode;
    private boolean autoMode;
    private int autoDelaySeconds;
    private boolean waiting;
    private String thinkingSpeaker;
    private String streamingSpeaker = "";
    private StringBuilder streaming;

    private int scrollPx;
    private EditBox input;
    private Button sendButton;
    private Button regenButton;
    private Button deleteButton;
    private Button modeButton;
    private Button autoButton;
    private int pingTimer;

    public GroupChatScreen(
            String groupName,
            String userName,
            List<GroupMemberInfo> members,
            boolean radioMode,
            boolean autoMode,
            int autoDelaySeconds,
            boolean waiting,
            String thinkingSpeaker,
            List<GroupChatLine> history
    ) {
        super(Component.literal(groupName));
        this.groupName = groupName;
        this.userName = userName;
        this.members = new ArrayList<>(members);
        this.radioMode = radioMode;
        this.autoMode = autoMode;
        this.autoDelaySeconds = autoDelaySeconds;
        this.waiting = waiting;
        this.thinkingSpeaker = thinkingSpeaker == null ? "" : thinkingSpeaker;
        this.lines = new ArrayList<>(history);
    }

    public String groupName() { return groupName; }

    private int panelW() { return Math.min(width - 20, 460); }
    private int left() { return (width - panelW()) / 2; }
    private int top() { return 28; }
    private int bottom() { return height - 40; }

    @Override
    protected void init()
    {
        String keep = input == null ? "" : input.getValue();
        int l = left(), w = panelW();

        input = new EditBox(font, l, height - 28, w - 72, 20, Component.empty());
        input.setMaxLength(Tuning.chatInputMax());
        input.setValue(keep);
        addRenderableWidget(input);
        setInitialFocus(input);

        sendButton = addRenderableWidget(new IconButton(l + w - 68, height - 28, 20,
                Component.translatable("stcraft.chat.send"), b -> send(), IconButton.ARROW_UP));
        regenButton = addRenderableWidget(new IconButton(l + w - 44, height - 28, 20,
                Component.translatable("stcraft.chat.regenerate"), b -> regenerate(), IconButton.REFRESH));
        deleteButton = addRenderableWidget(new IconButton(l + w - 20, height - 28, 20,
                Component.translatable("stcraft.chat.delete_last"), b -> deleteLast(), IconButton.CROSS));

        modeButton = addRenderableWidget(Button.builder(modeLabel(), b -> toggleMode())
                .bounds(l, 5, 64, 18)
                .build());
        autoButton = addRenderableWidget(Button.builder(autoLabel(), b -> toggleAuto())
                .bounds(l + w - 70, 5, 70, 18)
                .build());

        refreshTopButtons();
        updateButtons();
        rebuild();

        PacketDistributor.sendToServer(new GroupChatStatePayload(true));
    }

    @Override
    public void tick()
    {
        super.tick();
        if (++pingTimer >= 20) {
            pingTimer = 0;
            PacketDistributor.sendToServer(new GroupChatStatePayload(true));
        }
    }

    @Override
    public void removed()
    {
        if (minecraft != null && minecraft.getConnection() != null) {
            PacketDistributor.sendToServer(new GroupChatStatePayload(false));
        }
    }

    private Component modeLabel()
    {
        return radioMode
                ? Component.translatable("stcraft.group.gui.mode_radio").withStyle(ChatFormatting.GREEN)
                : Component.translatable("stcraft.group.gui.mode_local").withStyle(ChatFormatting.AQUA);
    }

    private Component autoLabel()
    {
        return autoMode
                ? Component.translatable("stcraft.group.auto.on", autoDelaySeconds).withStyle(ChatFormatting.LIGHT_PURPLE)
                : Component.translatable("stcraft.group.auto.off").withStyle(ChatFormatting.GRAY);
    }

    private void refreshTopButtons()
    {
        if (modeButton != null) {
            modeButton.setMessage(modeLabel());
            int range = (int) Math.round(Tuning.chatRange());
            Component tip = radioMode
                    ? Component.translatable("stcraft.group.gui.mode_radio_tip")
                    : Component.translatable("stcraft.group.gui.mode_local_tip", range);
            modeButton.setTooltip(Tooltip.create(tip));
        }
        if (autoButton != null) {
            autoButton.setMessage(autoLabel());
            autoButton.setTooltip(Tooltip.create(Component.translatable("stcraft.group.gui.auto_tip", autoDelaySeconds)));
        }
    }

    private void toggleMode()
    {
        radioMode = !radioMode;
        refreshTopButtons();
    }

    private void toggleAuto()
    {
        PacketDistributor.sendToServer(new GroupChatActionPayload(GroupChatActionPayload.TOGGLE_AUTO, radioMode));
    }

    private boolean hasPlayerMessage()
    {
        for (GroupChatLine l : lines) {
            if (l.role() == ChatLine.PLAYER) return true;
        }
        return false;
    }

    private void updateButtons()
    {
        if (sendButton != null) sendButton.active = !waiting;
        if (regenButton != null) regenButton.active = !waiting && hasPlayerMessage();
        if (deleteButton != null) deleteButton.active = !waiting && !lines.isEmpty();
    }

    private void send()
    {
        String text = input.getValue().trim();
        if (text.isEmpty() || waiting) return;
        while (!lines.isEmpty() && lines.get(lines.size() - 1).role() == ChatLine.ERROR) {
            lines.remove(lines.size() - 1);
        }
        lines.add(new GroupChatLine(ChatLine.PLAYER, userName, text));
        PacketDistributor.sendToServer(new GroupChatSendPayload(text, radioMode));
        input.setValue("");
        waiting = true;
        thinkingSpeaker = "";
        scrollPx = 0;
        updateButtons();
        rebuild();
    }

    private void regenerate()
    {
        if (waiting || !hasPlayerMessage()) return;
        PacketDistributor.sendToServer(new GroupChatActionPayload(GroupChatActionPayload.REGENERATE, radioMode));
        streaming = null;
        streamingSpeaker = "";
        waiting = true;
        thinkingSpeaker = "";
        scrollPx = 0;
        updateButtons();
        rebuild();
    }

    private void deleteLast()
    {
        if (waiting || lines.isEmpty()) return;
        PacketDistributor.sendToServer(new GroupChatActionPayload(GroupChatActionPayload.DELETE_LAST, radioMode));
    }

    public void setMembers(List<GroupMemberInfo> updatedMembers)
    {
        members.clear();
        members.addAll(updatedMembers);
    }

    public void setHistory(
            List<GroupMemberInfo> updatedMembers,
            boolean isAuto,
            int autoDelay,
            boolean isWaiting,
            String curThinkingSpeaker,
            List<GroupChatLine> history
    ) {
        members.clear();
        members.addAll(updatedMembers);
        autoMode = isAuto;
        autoDelaySeconds = autoDelay;
        lines.clear();
        lines.addAll(history);
        streaming = null;
        streamingSpeaker = "";
        waiting = isWaiting;
        thinkingSpeaker = curThinkingSpeaker == null ? "" : curThinkingSpeaker;
        refreshTopButtons();
        updateButtons();
        rebuild();
    }

    public void addReply(GroupChatLine line, boolean moreWaiting, String nextSpeaker)
    {
        if (line != null && (!line.text().isEmpty() || line.role() != ChatLine.COMPANION)) {
            lines.add(line);
        }
        streaming = null;
        streamingSpeaker = "";
        waiting = moreWaiting;
        thinkingSpeaker = nextSpeaker == null ? "" : nextSpeaker;
        updateButtons();
        rebuild();
    }

    public void appendDelta(String speaker, String delta)
    {
        if (streaming == null || !streamingSpeaker.equals(speaker)) {
            streaming = new StringBuilder();
            streamingSpeaker = speaker == null ? "" : speaker;
        }
        streaming.append(delta);
        rebuild();
    }

    // ---------- вёрстка ----------

    private void rebuild()
    {
        if (font == null) return;
        blocks.clear();
        int w = panelW() - 2 * PAD;
        for (GroupChatLine l : lines) {
            blocks.add(new Block(font.split(format(l), w)));
        }
        if (streaming != null && !streaming.isEmpty()) {
            String spk = streamingSpeaker.isEmpty() ? "?" : streamingSpeaker;
            blocks.add(new Block(font.split(format(new GroupChatLine(ChatLine.COMPANION, spk, streaming.toString())), w)));
        } else if (waiting) {
            Component think = thinkingSpeaker.isBlank()
                    ? Component.translatable("stcraft.chat.thinking").withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
                    : Component.literal(thinkingSpeaker + " ")
                            .append(Component.translatable("stcraft.chat.thinking"))
                            .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC);
            blocks.add(new Block(font.split(think, w)));
        }
    }

    private Component format(GroupChatLine l)
    {
        return switch (l.role()) {
            case ChatLine.PLAYER -> {
                String spk = l.speaker().isBlank() ? userName : l.speaker();
                yield ChatFormat.speaker(spk, ChatFormatting.GOLD, highlightMentionsOrMarkdown(l.text()));
            }
            case ChatLine.COMPANION -> {
                String spk = l.speaker().isBlank() ? "?" : l.speaker();
                yield ChatFormat.speakerMarkdown(spk, ChatFormatting.AQUA, l.text());
            }
            case ChatLine.ERROR -> ChatFormat.errorNotice(l.text(), l.args());
            case ChatLine.INFO -> ChatFormat.infoNotice(l.text(), l.args());
            default -> ChatFormat.systemNotice(l.text(), l.args());
        };
    }

    private Component highlightMentionsOrMarkdown(String text)
    {
        if (text == null || text.indexOf('@') < 0 || members.isEmpty()) {
            return ChatFormat.markdown(text);
        }
        List<MentionParser.Candidate<String>> cands = new ArrayList<>(members.size());
        for (int i = 0; i < members.size(); i++) {
            String mn = members.get(i).name();
            cands.add(new MentionParser.Candidate<>(mn, mn, true, i, mn));
        }
        MentionParser.Parsed<String> parsed = MentionParser.parse(text, cands);
        if (!parsed.hasMentions()) {
            return ChatFormat.markdown(text);
        }
        return parsed.formatHighlighted(ChatFormatting.WHITE, ChatFormatting.AQUA);
    }

    /** Tab-автодополнение @<имя> в поле ввода группового чата. */
    private boolean tryAutocompleteMention()
    {
        if (input == null || !input.isFocused() || members.isEmpty()) return false;
        String val = input.getValue();
        int cursor = input.getCursorPosition();
        if (cursor <= 0 || cursor > val.length()) return false;

        int at = val.lastIndexOf('@', cursor - 1);
        if (at < 0) return false;
        if (at > 0 && Character.isLetterOrDigit(val.charAt(at - 1))) return false;

        String prefix = val.substring(at + 1, cursor).replace("\"", "");
        String lower = prefix.toLowerCase(Locale.ROOT);
        for (GroupMemberInfo mi : members) {
            String mn = mi.name();
            if (mn.toLowerCase(Locale.ROOT).startsWith(lower)) {
                String completed = "@" + mn + " ";
                String nextVal = val.substring(0, at) + completed + val.substring(cursor);
                if (nextVal.length() <= Tuning.chatInputMax()) {
                    input.setValue(nextVal);
                    input.setCursorPosition(at + completed.length());
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers)
    {
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            send();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB && tryAutocompleteMention()) {
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy)
    {
        scrollPx = Math.max(0, scrollPx + (int) (sy * 20));
        return true;
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt)
    {
        g.fill(0, 0, width, height, 0x66000000);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt)
    {
        super.render(g, mx, my, pt);
        int l = left(), r = l + panelW(), t = top(), b = bottom();
        g.fill(l, t, r, b, 0xB0101015);

        MutableComponent header = Component.literal(groupName).withStyle(ChatFormatting.AQUA)
                .append(Component.literal(" · ").withStyle(ChatFormatting.GRAY))
                .append(Component.translatable("stcraft.group.gui.members_count", members.size())
                        .withStyle(ChatFormatting.GRAY));
        int headerY = 10;
        g.drawCenteredString(font, header, width / 2, headerY, 0xFFFFFFFF);

        // При наведении на название группы или "участников: N" рисуем тултип ПОСЛЕ disableScissor и ниже заголовка
        int lh = font.lineHeight + 1;
        int contentH = 0;
        for (Block bl : blocks) contentH += bl.lines().size() * lh;
        if (!blocks.isEmpty()) contentH += GAP * (blocks.size() - 1);
        int viewH = b - t - 2 * PAD;
        scrollPx = Math.min(scrollPx, Math.max(0, contentH - viewH));

        g.enableScissor(l, t, r, b);
        int y = b - PAD - contentH + scrollPx;
        for (Block bl : blocks) {
            for (FormattedCharSequence s : bl.lines()) {
                g.drawString(font, s, l + PAD, y, 0xFFFFFFFF);
                y += lh;
            }
            y += GAP;
        }
        g.disableScissor();

        int headerW = font.width(header);
        int headerX0 = width / 2 - headerW / 2 - 4;
        int headerX1 = width / 2 + headerW / 2 + 4;
        if (!members.isEmpty() && mx >= headerX0 && mx <= headerX1 && my >= headerY - 3 && my <= headerY + font.lineHeight + 3) {
            List<Component> tooltip = new ArrayList<>(members.size());
            for (GroupMemberInfo mi : members) {
                tooltip.add(mi.formatComponent());
            }
            int tipY = headerY + font.lineHeight + 16;
            g.renderComponentTooltip(font, tooltip, mx, tipY);
        }
    }
}
