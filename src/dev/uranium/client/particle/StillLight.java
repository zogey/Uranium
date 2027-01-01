package dev.uranium.client.particle;

/**
 * particles.kept_light: a particle looks up its light again only when it is in another block or when blocks or light may have changed. Both happen with a tick, a packet, a task
 * or the light update before a frame, and many frames lie in between.
 */
public final class StillLight {
	private static boolean on = true;
	/** Counts everything that may change blocks or light. Only the render thread writes it, and never while helpers collect particles. */
	private static int moment = 1;

	private StillLight() {
	}

	/** Only between two frames. */
	public static void use(boolean on) {
		StillLight.on = on;
	}

	public static boolean isOn() {
		return on;
	}

	public static void somethingHappened() {
		moment++;
	}

	public static int moment() {
		return moment;
	}
}
