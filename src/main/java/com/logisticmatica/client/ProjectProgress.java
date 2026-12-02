package com.logisticmatica.client;

import javax.annotation.Nullable;

import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListEntry;

import com.logisticmatica.share.ShareProtocol;

/**
 * Build and collection progress of one material list, in per mille.
 *
 * @param builtPermille share of all required blocks that are already placed correctly
 * @param collectedPermille share of the still missing blocks that are already available (inventory and
 *                          bound containers)
 */
public record ProjectProgress(int builtPermille, int collectedPermille) {
	@Nullable
	public static ProjectProgress of(@Nullable MaterialListBase materialList) {
		if (materialList == null) return null;
		long total = 0L;
		long missing = 0L;
		long covered = 0L;
		for (MaterialListEntry entry : materialList.getMaterialsAll()) {
			long entryTotal = Math.max(0, entry.getCountTotal());
			long entryMissing = Math.max(0, Math.min(entryTotal, entry.getCountMissing()));
			total += entryTotal;
			missing += entryMissing;
			covered += Math.min(entryMissing, Math.max(0, entry.getCountAvailable()));
		}
		if (total <= 0L) return null;
		int built = permille(total - missing, total);
		int collected = missing <= 0L ? ShareProtocol.PERMILLE : permille(covered, missing);
		return new ProjectProgress(built, collected);
	}

	public static int permille(long part, long whole) {
		if (whole <= 0L) return 0;
		long value = part * ShareProtocol.PERMILLE / whole;
		return (int) Math.max(0L, Math.min(ShareProtocol.PERMILLE, value));
	}

	/** "42.5%". */
	public static String percent(int permille) {
		return (permille / 10) + "." + (permille % 10) + "%";
	}
}
