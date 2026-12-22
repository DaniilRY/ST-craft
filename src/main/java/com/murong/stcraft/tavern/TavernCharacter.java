package com.murong.stcraft.tavern;

import java.util.List;

public record TavernCharacter(
        String name,
        String avatar,
        String description,
        String personality,
        String scenario,
        String firstMes,
        String mesExample,
        String systemPrompt,
        String postHistoryInstructions,
        String creatorNotes,
        String depthPrompt,
        int depthPromptDepth,
        String depthPromptRole,
        String world,
        List<Lorebook.Entry> embeddedBook,
        String activeChat
) {}
