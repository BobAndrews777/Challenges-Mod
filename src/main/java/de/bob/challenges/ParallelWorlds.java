package de.bob.challenges;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Parallelwelten der Mod (gleicher Seed wie die Hauptwelt), jeweils mit eigenem Nether.
 * Platz 1 und 2 sind die Team-Welten des Mob Army Battle (rot/blau), Platz 3–8 kommen fürs Force Battle dazu.
 */
public final class ParallelWorlds {
	public static final int COUNT = 8;
	public static final List<ResourceKey<Level>> WORLDS = new ArrayList<>();
	public static final List<ResourceKey<Level>> NETHERS = new ArrayList<>();

	static {
		for (int i = 1; i <= COUNT; i++) {
			String base = i == 1 ? "rot" : i == 2 ? "blau" : "welt_" + i;
			WORLDS.add(ResourceKey.create(Registries.DIMENSION, ChallengesMod.id(i <= 2 ? base + "_welt" : base)));
			NETHERS.add(ResourceKey.create(Registries.DIMENSION, ChallengesMod.id(base + "_nether")));
		}
	}

	private ParallelWorlds() {
	}

	/** Platz (0–7) der Welt oder ihres Nethers, -1 = keine Parallelwelt */
	public static int slotOf(ResourceKey<Level> key) {
		int slot = WORLDS.indexOf(key);
		return slot >= 0 ? slot : NETHERS.indexOf(key);
	}

	/** Wohin ein Netherportal aus dieser Parallelwelt führt (null = normal) */
	public static ResourceKey<Level> portalTarget(ResourceKey<Level> from) {
		int slot = WORLDS.indexOf(from);
		if (slot >= 0) {
			return NETHERS.get(slot);
		}
		slot = NETHERS.indexOf(from);
		return slot >= 0 ? WORLDS.get(slot) : null;
	}
}
