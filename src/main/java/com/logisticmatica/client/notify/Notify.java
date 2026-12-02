package com.logisticmatica.client.notify;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.util.InfoUtils;
import fi.dy.masa.malilib.util.StringUtils;

import com.logisticmatica.client.config.ActivityOutput;
import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.config.FeedbackLevel;

/**
 * Logisticmatica's own messages. They appear as small dark pop-ups that keep clear of the screen
 * content: in our menus at the top right next to the tab row, while playing at a configurable spot
 * (middle right by default, away from the minimap, block info, HUD, chat and hotbar).
 *
 * <p>A pop-up's timer starts when it is first drawn, so a message that arrives while a chest or the
 * inventory is open waits until it can be seen. Repeats of the newest message are merged ("x2").
 */
public final class Notify {
	/** Unseen messages beyond this are dropped, oldest first. */
	private static final int MAX_QUEUED = 12;

	static final class Entry {
		final MessageType type;
		@Nullable final String title;
		final String text;
		final long durationMillis;
		long shownAtMillis = -1L;
		int repeats = 1;

		Entry(MessageType type, @Nullable String title, String text, long durationMillis) {
			this.type = type;
			this.title = title;
			this.text = text;
			this.durationMillis = durationMillis;
		}

		boolean expired(long now) {
			return this.shownAtMillis >= 0 && now - this.shownAtMillis >= this.durationMillis;
		}
	}

	private static final List<Entry> ENTRIES = new ArrayList<>();

	private Notify() {}

	/**
	 * Feedback on the player's own action, or a problem. With "Action Feedback: Only problems",
	 * confirmations (INFO/SUCCESS) are skipped; warnings and errors always show.
	 */
	public static void show(MessageType type, String translationKey, Object... args) {
		if ((type == MessageType.INFO || type == MessageType.SUCCESS)
				&& Configs.Notifications.FEEDBACK.getOptionListValue() == FeedbackLevel.PROBLEMS) {
			return;
		}
		post(type, null, StringUtils.translate(translationKey, args));
	}

	/** Same as {@link #show}, but also plays the "this is for you" sound when enabled. */
	public static void showForMe(MessageType type, String translationKey, Object... args) {
		post(type, null, StringUtils.translate(translationKey, args));
		pingIfEnabled();
	}

	/**
	 * A change another player made in a shared project. Goes to pop-ups, chat, both or nowhere,
	 * depending on "Team Activity Output".
	 */
	public static void activity(String projectName, String line, boolean forMe) {
		ActivityOutput output = (ActivityOutput) Configs.Notifications.ACTIVITY_OUTPUT.getOptionListValue();
		if (output == ActivityOutput.OFF) return;
		if (output.popup()) post(MessageType.INFO, projectName, line);
		if (output.chat()) {
			Minecraft.getInstance().execute(() -> InfoUtils.sendVanillaMessage(Component.literal("[" + projectName + "] ")
					.withStyle(ChatFormatting.GOLD).append(Component.literal(line).withStyle(ChatFormatting.WHITE))));
		}
		if (forMe) pingIfEnabled();
	}

	private static void pingIfEnabled() {
		if (!Configs.Notifications.SOUND_FOR_ME.getBooleanValue()) return;
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING.value(), 1.6F, 0.6F)));
	}

	private static void post(MessageType type, @Nullable String title, String text) {
		long seconds = Configs.Notifications.POPUP_SECONDS.getIntegerValue();
		// Problems stay a little longer: they usually ask the player to do something.
		long duration = seconds * (type == MessageType.ERROR || type == MessageType.WARNING ? 1_500L : 1_000L);
		Entry entry = new Entry(type, title, text, duration);
		Minecraft mc = Minecraft.getInstance();
		if (mc.isSameThread()) add(entry);
		else mc.execute(() -> add(entry));
	}

	private static void add(Entry entry) {
		if (!ENTRIES.isEmpty()) {
			Entry last = ENTRIES.get(ENTRIES.size() - 1);
			if (last.type == entry.type && last.text.equals(entry.text) && java.util.Objects.equals(last.title, entry.title)) {
				last.repeats++;
				// Restart the timer so the merged message stays readable.
				if (last.shownAtMillis >= 0) last.shownAtMillis = System.currentTimeMillis();
				return;
			}
		}
		ENTRIES.add(entry);
		while (ENTRIES.size() > MAX_QUEUED) ENTRIES.remove(0);
	}

	/** The messages to draw now, oldest first; starts their timers and drops expired ones. */
	static List<Entry> visible(long now) {
		ENTRIES.removeIf(entry -> entry.expired(now));
		int max = Configs.Notifications.POPUP_MAX_VISIBLE.getIntegerValue();
		List<Entry> visible = new ArrayList<>(Math.min(max, ENTRIES.size()));
		for (Entry entry : ENTRIES) {
			if (visible.size() >= max) break;
			if (entry.shownAtMillis < 0) entry.shownAtMillis = now;
			visible.add(entry);
		}
		return visible;
	}

	/** Removes every pending message, for example when leaving a world. */
	public static void clear() {
		ENTRIES.clear();
	}
}
