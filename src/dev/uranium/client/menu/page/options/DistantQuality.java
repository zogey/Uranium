package dev.uranium.client.menu.page.options;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the steps of Distant Quality hold. This is the only place that says it. High is what everybody has who never chose.
 *
 * @param stairsAndFences null: this step leaves them as they are, because they do nothing without Exact Buildings. High has them off and Ultra on.
 *                        Where they can't be on, there is no Ultra
 */
record DistantQuality(int pixels, boolean exactBuildings, boolean shading, @Nullable Boolean stairsAndFences) {
	/** Low, Medium, High, Ultra. */
	private static final List<DistantQuality> ALL = List.of(
		new DistantQuality(3, false, true, null),
		new DistantQuality(2, false, true, null),
		new DistantQuality(2, true, true, false),
		new DistantQuality(1, true, true, true)
	);

	/** Without Exact Buildings High would be the same as Medium, so the steps end there. */
	static List<DistantQuality> steps(boolean canBeExact, boolean canHaveStairs) {
		return ALL.subList(0, !canBeExact ? 2 : canHaveStairs ? 4 : 3);
	}
}
