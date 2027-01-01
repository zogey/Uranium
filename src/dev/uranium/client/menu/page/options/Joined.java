package dev.uranium.client.menu.page.options;

import dev.uranium.client.distant.BlendedLand;
import dev.uranium.client.distant.CalmLand;
import dev.uranium.client.distant.Detail;
import dev.uranium.client.distant.LandShading;
import dev.uranium.client.distant.SoftChanges;
import dev.uranium.client.menu.page.Words;
import dev.uranium.distant.BlendedColors;
import dev.uranium.distant.CalmColors;
import dev.uranium.distant.LandBuildings;
import dev.uranium.distant.Shading;
import dev.uranium.distant.Shapes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.Options;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.locale.Language;

/**
 * One setting in front of several others, for both looks of the menus. It has no line of its own in uranium.properties: it says which step the others are, or
 * Custom, and showing it changes nothing. Made anew for each page that is opened; it knows the player's own mix as long as that page is there.
 */
final class Joined {
	static final int CUSTOM = Presets.CUSTOM;
	/** Minecraft's own value of Chunk Fade. */
	private static final double CHUNK_FADE = 0.75;
	private final String key;
	private final Presets presets;
	private final Supplier<String> lock;
	private String notice = "";
	/** Those of its parts that work after a restart. */
	private final List<String> restarting = new ArrayList<>();

	private Joined(String key, int count, Supplier<String> lock, Function<Joined, List<Presets.Part<?>>> parts) {
		this.key = key;
		this.lock = lock;
		this.presets = new Presets(parts.apply(this), count);
	}

	/** Low, Medium, High and Ultra. */
	static Joined quality() {
		return quality(Optimizations.isOnByItself(LandBuildings.NAME));
	}

	/** @param canBeExact false beside a mod that is in the way of Exact Buildings, or after they failed: then no step looks at them */
	static Joined quality(boolean canBeExact) {
		boolean canHaveStairs = canBeExact && Optimizations.isWanted("distant.plants");
		List<DistantQuality> steps = DistantQuality.steps(canBeExact, canHaveStairs);
		return new Joined("uranium.quality.level", steps.size(), () -> "", joined -> {
			List<Presets.Part<?>> parts = new ArrayList<>();
			parts.add(new Presets.Part<>(Detail::pixels, Detail::choosePixels, steps.stream().map(DistantQuality::pixels).toList()));
			parts.add(new Presets.Part<>(Shading::isOn, LandShading::turn, steps.stream().map(DistantQuality::shading).toList()));
			if (canBeExact) {
				parts.add(joined.part(LandBuildings.NAME, steps.stream().map(DistantQuality::exactBuildings).toList()));
			}

			if (canHaveStairs) {
				parts.add(joined.part(Shapes.NAME, steps.stream().map(DistantQuality::stairsAndFences).toList()));
			}

			return parts;
		});
	}

	/** Simple, Exact and Full. Stairs and Fences do nothing without Exact Buildings, so Simple leaves them as they are. */
	static Joined buildings() {
		return buildings(Optimizations.isWanted("distant.plants"));
	}

	/** @param canBeFull Stairs and Fences need the plants. Without those there is no Full */
	static Joined buildings(boolean canBeFull) {
		return new Joined("uranium.quality.buildings", canBeFull ? 3 : 2, () -> Optimizations.whyNotByItself(LandBuildings.NAME), joined -> {
			List<Presets.Part<?>> parts = new ArrayList<>();
			parts.add(joined.part(LandBuildings.NAME, List.of(false, true, true)));
			if (canBeFull) {
				parts.add(joined.part(Shapes.NAME, Arrays.asList(null, false, true)));
			}

			return parts;
		});
	}

	/** Each Block and Smooth. */
	static Joined colors() {
		return new Joined("uranium.quality.colors", 2, () -> "", joined -> List.of(
			new Presets.Part<>(CalmColors::isOn, CalmLand::turn, List.of(false, true)),
			new Presets.Part<>(BlendedColors::isOn, BlendedLand::turn, List.of(false, true))
		));
	}

	/** Off, Chunks, and Chunks and Land. The chunks are Minecraft's own setting, so this does something without distant land too. */
	static Joined fadeIn(Options options) {
		return new Joined("uranium.quality.fade_in", 3, () -> "", joined -> List.of(
			new Presets.Part<>(options.chunkSectionFadeInTime()::get, options.chunkSectionFadeInTime()::set, List.of(0.0, CHUNK_FADE, CHUNK_FADE)),
			new Presets.Part<>(SoftChanges::isOn, SoftChanges::turn, List.of(false, false, true))
		));
	}

	private Presets.Part<Boolean> part(String id, List<Boolean> values) {
		this.restarting.add(id);
		return new Presets.Part<>(() -> Optimizations.isWanted(id), on -> this.notice = Optimizations.choose(id, on), values);
	}

	/** Its name in the language file. */
	String key() {
		return this.key;
	}

	/** How many steps can be chosen. Custom is none of them. */
	int count() {
		return this.presets.count();
	}

	/** 0 to count - 1 or CUSTOM, from what is wanted, also if it waits for a restart. */
	int current() {
		return this.presets.current();
	}

	/** Whether there is a mix of the player's own, in use or to come back to. */
	boolean hasMix() {
		return this.presets.hasMix();
	}

	/** The name of a step, or "Custom". */
	String name(int step) {
		return I18n.get(step == CUSTOM ? "uranium.quality.custom" : this.key + "." + step);
	}

	/**
	 * Changes only the settings behind it and saves them; Minecraft's are saved with the page. CUSTOM puts the player's own mix back.
	 *
	 * @return what the player should know now, once for all of them: that it needs a restart or wasn't saved, or nothing
	 */
	String choose(int step) {
		this.notice = "";
		this.presets.choose(step);
		return this.said();
	}

	/** 1 for the next step, -1 for the one before. Goes around, and comes by the player's own mix if there was one. Returns the same as choose. */
	String step(int direction) {
		this.notice = "";
		this.presets.step(direction);
		return this.said();
	}

	/** A restart is still needed after a step that itself changed nothing that needs one. */
	private String said() {
		return this.notice.isEmpty() && this.restarting.stream().anyMatch(Optimizations::waitsForRestart) ? Words.ours("uranium.optimizations.restart") : this.notice;
	}

	/** What it is, and what the step does that is chosen now. */
	String tip() {
		return this.withStep(I18n.get(this.key + ".tip"));
	}

	/** This, and below it what the step does that is chosen now. */
	String withStep(String text) {
		String step = this.key + "." + this.current() + ".tip";
		return text + (Language.getInstance().has(step) ? "\n" + I18n.get(step) : "");
	}

	/** Why it can't be changed, or nothing. That Distant Land is off is for the page to say. */
	String whyLocked() {
		return this.lock.get();
	}
}
