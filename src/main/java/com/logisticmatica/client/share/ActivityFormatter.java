package com.logisticmatica.client.share;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.annotation.Nullable;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import fi.dy.masa.malilib.util.StringUtils;

import com.logisticmatica.client.ProjectStatusPresentation;
import com.logisticmatica.client.Substitutions;
import com.logisticmatica.share.ActivityType;
import com.logisticmatica.share.ProjectStatus;
import com.logisticmatica.share.ShareAccess;
import com.logisticmatica.share.SharedActivityEntry;
import com.logisticmatica.share.SubstitutionChanges;

/** Turns stable activity identifiers from the server into short, localized lines. */
public final class ActivityFormatter {
	private static final int MAX_ITEMS = 4;
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
	private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.ENGLISH);

	private ActivityFormatter() {}

	/** "Name did something", without the time. */
	public static String describe(SharedActivityEntry entry) {
		ActivityType type = ActivityType.byNameOrNull(entry.type());
		if (type == null) return StringUtils.translate("logisticmatica.activity.unknown", entry.actorName());
		List<String> args = entry.arguments();
		return switch (type) {
			case STATUS -> StringUtils.translate(type.translationKey(), entry.actorName(), status(arg(args, 0)));
			case PUBLIC_ACCESS -> StringUtils.translate(type.translationKey(), entry.actorName(), access(arg(args, 0)));
			case TRANSFORM -> StringUtils.translate(type.translationKey(), entry.actorName(),
					arg(args, 1) + " " + arg(args, 2) + " " + arg(args, 3), dimension(arg(args, 0)));
			case SCHEMATIC -> StringUtils.translate(type.translationKey(), entry.actorName(), size(arg(args, 0)));
			case CONTAINER_MARKED, CONTAINER_UNMARKED -> StringUtils.translate(type.translationKey(),
					entry.actorName(), arg(args, 0) + " " + arg(args, 1) + " " + arg(args, 2));
			case ASSIGNMENT_CREATED, ASSIGNMENT_UPDATED, ASSIGNMENT_REMOVED ->
					// The assignee reads "asked you" instead of their own name.
					isLocalPlayer(arg(args, 0))
							? StringUtils.translate(type.translationKey() + ".you", entry.actorName(),
									arg(args, 2) + "x " + itemName(arg(args, 1)))
							: StringUtils.translate(type.translationKey(), entry.actorName(), arg(args, 0),
									arg(args, 2) + "x " + itemName(arg(args, 1)));
			case ASSIGNMENT_COMPLETED -> StringUtils.translate(type.translationKey(), entry.actorName(), arg(args, 0),
					arg(args, 2) + "x " + itemName(arg(args, 1)));
			case INVENTORY -> inventory(entry);
			case SUBSTITUTIONS -> swaps(entry);
			default -> StringUtils.translate(type.translationKey(), entry.actorName(), arg(args, 0));
		};
	}

	/**
	 * "Alex swapped all Spruce → Dark Oak (3 block types)." from the changes a 0.2.2+ server records;
	 * older entries only know how many swaps were active.
	 */
	private static String swaps(SharedActivityEntry entry) {
		List<String> args = entry.arguments();
		String actor = entry.actorName();
		Map<String, String> changes = args.size() >= 2 ? SubstitutionChanges.decode(args.get(1)) : Map.of();
		if (changes.isEmpty()) {
			return StringUtils.translate("logisticmatica.activity.substitutions", actor, arg(args, 0));
		}
		int total = Math.max(changes.size(), parseInt(arg(args, 2), changes.size()));
		Map<String, String> set = new java.util.LinkedHashMap<>();
		changes.forEach((from, to) -> { if (!to.isEmpty()) set.put(from, to); });
		if (set.isEmpty()) {
			if ("0".equals(arg(args, 0))) return StringUtils.translate("logisticmatica.activity.substitutions.reset_all", actor);
			if (total == 1) {
				return StringUtils.translate("logisticmatica.activity.substitutions.reset_one", actor,
						blockName(changes.keySet().iterator().next()));
			}
			return StringUtils.translate("logisticmatica.activity.substitutions.reset_many", actor, total);
		}
		String fromFamily = commonFamily(set.keySet());
		String toFamily = commonFamily(set.values());
		// Only the first pairs fit into the history; when every listed one is the same wood or stone
		// swap and nothing was undone, it is a type swap.
		if (total >= 2 && set.size() == changes.size() && fromFamily != null && toFamily != null
				&& !fromFamily.equals(toFamily)) {
			return StringUtils.translate("logisticmatica.activity.substitutions.family", actor,
					Substitutions.familyName(fromFamily), Substitutions.familyName(toFamily), total);
		}
		Map.Entry<String, String> first = set.entrySet().iterator().next();
		if (total == 1) {
			return StringUtils.translate("logisticmatica.activity.substitutions.one", actor,
					blockName(first.getKey()), blockName(first.getValue()));
		}
		return StringUtils.translate("logisticmatica.activity.substitutions.many", actor,
				blockName(first.getKey()), blockName(first.getValue()), total - 1);
	}

	@Nullable
	private static String commonFamily(java.util.Collection<String> ids) {
		String common = null;
		for (String id : ids) {
			net.minecraft.world.level.block.Block block = Substitutions.blockOf(id);
			String family = block == null ? null : Substitutions.familyOf(block);
			if (family == null || (common != null && !common.equals(family))) return null;
			common = family;
		}
		return common;
	}

	private static String blockName(String id) {
		net.minecraft.world.level.block.Block block = Substitutions.blockOf(id);
		if (block != null) return block.getName().getString();
		int colon = id.indexOf(':');
		return colon >= 0 ? id.substring(colon + 1) : id;
	}

	private static int parseInt(String raw, int fallback) {
		try {
			return Integer.parseInt(raw);
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	/** True when the entry names this player as the one it is about (assignee, invitee, ...). */
	public static boolean concernsLocalPlayer(ActivityType type, SharedActivityEntry entry) {
		return switch (type) {
			case ASSIGNMENT_CREATED, ASSIGNMENT_UPDATED, ASSIGNMENT_REMOVED, MEMBER_INVITED, MEMBER_REMOVED,
					PERMISSIONS, ACCESS_APPROVED, ACCESS_DECLINED -> isLocalPlayer(arg(entry.arguments(), 0));
			default -> false;
		};
	}

	private static boolean isLocalPlayer(String name) {
		net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
		return mc.player != null && !name.isEmpty() && mc.player.getName().getString().equalsIgnoreCase(name);
	}

	/** Short local time, with the date when the entry is not from today. */
	public static String time(long epochMillis) {
		LocalDateTime time = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
		boolean today = time.toLocalDate().equals(LocalDateTime.now().toLocalDate());
		return (today ? TIME : DATE_TIME).format(time);
	}

	private static String inventory(SharedActivityEntry entry) {
		boolean deposited = entry.items().values().stream().anyMatch(value -> value > 0);
		boolean withdrawn = entry.items().values().stream().anyMatch(value -> value < 0);
		if (deposited && withdrawn) {
			return StringUtils.translate("logisticmatica.activity.inventory.both", entry.actorName(),
					items(entry.items(), true), items(entry.items(), false));
		}
		return StringUtils.translate(deposited ? "logisticmatica.activity.inventory.deposited"
				: "logisticmatica.activity.inventory.withdrawn", entry.actorName(), items(entry.items(), deposited));
	}

	/** "64x Stone, 12x Glass and 3 more", largest changes first. */
	public static String items(Map<String, Integer> changes, boolean additions) {
		List<Map.Entry<String, Integer>> entries = changes.entrySet().stream()
				.filter(entry -> additions ? entry.getValue() > 0 : entry.getValue() < 0)
				.sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(entry -> Math.abs(entry.getValue()))
						.reversed().thenComparing(Map.Entry::getKey))
				.toList();
		if (entries.isEmpty()) return StringUtils.translate("logisticmatica.share.activity.none");
		List<String> parts = new ArrayList<>();
		for (int i = 0; i < Math.min(MAX_ITEMS, entries.size()); i++) {
			Map.Entry<String, Integer> entry = entries.get(i);
			parts.add(Math.abs(entry.getValue()) + "x " + itemName(entry.getKey()));
		}
		if (entries.size() > MAX_ITEMS) {
			parts.add(StringUtils.translate("logisticmatica.share.activity.and_more", entries.size() - MAX_ITEMS));
		}
		return String.join(", ", parts);
	}

	public static String itemName(String id) {
		Identifier location = Identifier.tryParse(id);
		if (location == null) return id;
		Item item = BuiltInRegistries.ITEM.getValue(location);
		return item == Items.AIR ? id : new ItemStack(item).getHoverName().getString();
	}

	private static String status(String name) {
		try {
			return ProjectStatusPresentation.label(ProjectStatus.valueOf(name));
		} catch (IllegalArgumentException e) {
			return name;
		}
	}

	private static String access(String name) {
		try {
			return StringUtils.translate(ShareAccess.valueOf(name).publicRoleKey());
		} catch (IllegalArgumentException e) {
			return name;
		}
	}

	private static String dimension(String id) {
		int colon = id.indexOf(':');
		String path = colon >= 0 ? id.substring(colon + 1) : id;
		return switch (path) {
			case "overworld" -> StringUtils.translate("logisticmatica.dimension.overworld");
			case "the_nether" -> StringUtils.translate("logisticmatica.dimension.the_nether");
			case "the_end" -> StringUtils.translate("logisticmatica.dimension.the_end");
			default -> path;
		};
	}

	private static String size(String raw) {
		try {
			long bytes = Long.parseLong(raw);
			if (bytes < 1024) return bytes + " B";
			if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
			return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
		} catch (NumberFormatException e) {
			return raw;
		}
	}

	private static String arg(List<String> args, int index) {
		@Nullable String value = index < args.size() ? args.get(index) : null;
		return value == null ? "?" : value;
	}
}
