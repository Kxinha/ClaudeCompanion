package com.kxinha.claudecompanion.bot;

/** Outcome of a crafting attempt. made counts result items. */
public record CraftResult(int made, boolean needsTable, String message) {}
