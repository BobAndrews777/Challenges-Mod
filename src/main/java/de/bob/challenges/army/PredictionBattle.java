package de.bob.challenges.army;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import eu.pb4.sgui.api.elements.GuiElementBuilder;
import eu.pb4.sgui.api.gui.AnvilInputGui;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

import de.bob.challenges.ChallengeManager;
import de.bob.challenges.ChallengeSettings;
import de.bob.challenges.ParallelWorlds;

/**
 * Mob Army Battle – Modus „Vorhersage“:
 * 1. Ausrüsten (Randomizer, einstellbare Zeit): jeder in seiner eigenen Parallelwelt, Start-Kit mit Effizienz-V-Werkzeugen.
 * 2. Runden in der Arena: Ein Mob wird angesagt, jeder tippt, wie viele davon er in der Rundenzeit besiegt.
 *    Geschafft (oder mehr) = + Tipp als Punkte, weniger = − Tipp als Punkte. Danach der nächste Mob.
 */
public final class PredictionBattle {
	public static final String EQUIP = "EQUIP";
	public static final String PREDICT = "PREDICT";
	public static final String ROUND = "ROUND";
	public static final String END = "END";

	private static final int PREDICT_TICKS = 30 * 20;
	private static final int MAX_ALIVE = 3;
	private static final int RESPAWN_DELAY = 10 * 20;
	private static final String[] MOB_POOL = {"zombie", "skeleton", "spider", "creeper", "husk", "stray", "witch", "cave_spider",
			"pillager", "vindicator", "slime", "magma_cube", "blaze", "enderman", "silverfish", "zombified_piglin", "piglin",
			"wither_skeleton", "drowned", "phantom", "bogged", "breeze", "endermite", "hoglin", "ravager", "evoker"};

	private static final PredictionBattle INSTANCE = new PredictionBattle();
	private final Random random = new Random();

	private String phase = END;
	private long ticksLeft;
	private long tick;
	private int round;
	private EntityType<?> currentMob;
	private final Map<UUID, Integer> slots = new HashMap<>();
	private final Map<UUID, String> names = new HashMap<>();
	private final Map<UUID, Integer> points = new HashMap<>();
	private final Map<UUID, Integer> predictions = new HashMap<>();
	private final Map<UUID, Integer> kills = new HashMap<>();
	private final Map<UUID, Long> respawnAt = new HashMap<>();
	/** Arena pro Spieler (in seiner eigenen Welt) */
	private final Map<UUID, ArenaBuilder.Arena> arenas = new HashMap<>();
	/** Mob → Spieler, dem es gehört */
	private final Map<UUID, UUID> mobOwner = new HashMap<>();
	private final Set<UUID> usedMobs = new HashSet<>();
	private final List<String> usedTypes = new ArrayList<>();

	public static PredictionBattle get() {
		return INSTANCE;
	}

	private static ChallengeSettings s() {
		return ChallengeManager.get().settings();
	}

	public boolean active() {
		return !END.equals(phase);
	}

	public String phase() {
		return phase;
	}

	public boolean isOwnMob(Entity entity) {
		return !mobOwner.isEmpty() && mobOwner.containsKey(entity.getUUID());
	}

	public String status() {
		return switch (phase) {
			case EQUIP -> "Ausrüsten – noch " + ArmyBattle.time((int) ticksLeft);
			case PREDICT -> "Runde " + round + ": Tippen";
			case ROUND -> "Runde " + round + " läuft – noch " + ArmyBattle.time((int) ticksLeft);
			default -> "Aus";
		};
	}

	// ------------------------------------------------------------------
	// Start / Stopp
	// ------------------------------------------------------------------

	public String start(MinecraftServer server) {
		if (ArmyBattle.get().active()) {
			return "Erst das laufende Mob Army Battle (Wellen) beenden.";
		}
		stop(server);
		List<ServerPlayer> players = new ArrayList<>();
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (!player.isSpectator()) {
				players.add(player);
			}
		}
		if (players.isEmpty()) {
			return "Keine Spieler online.";
		}
		int slot = 0;
		BlockPos spawn = server.overworld().getRespawnData().pos();
		for (ServerPlayer player : players) {
			if (slot >= ParallelWorlds.COUNT) {
				player.sendSystemMessage(Component.literal("Zu viele Spieler – du schaust zu.").withStyle(ChatFormatting.GRAY));
				continue;
			}
			ServerLevel level = server.getLevel(ParallelWorlds.WORLDS.get(slot));
			if (level == null) {
				return "Die Parallelwelten fehlen – ist die Mod auf dem Server richtig installiert?";
			}
			slots.put(player.getUUID(), slot++);
			names.put(player.getUUID(), player.getName().getString());
			points.put(player.getUUID(), 0);
			player.getInventory().clearContent();
			player.setHealth(player.getMaxHealth());
			player.getFoodData().setFoodLevel(20);
			player.setGameMode(GameType.SURVIVAL);
			giveKit(server, player);
			player.teleportTo(level, spawn.getX() + 0.5, ArmyBattle.safeY(level, spawn.getX(), spawn.getZ()), spawn.getZ() + 0.5,
					Set.of(), player.getYRot(), player.getXRot(), true);
			title(player, Component.literal("Ausrüsten!").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD),
					Component.literal(s().predEquipMinutes + " Minuten, jeder in seiner eigenen Welt").withStyle(ChatFormatting.YELLOW));
		}
		phase = EQUIP;
		ticksLeft = s().predEquipMinutes * 60L * 20L;
		round = 0;
		usedTypes.clear();
		// neue Runde = Randomizer neu mischen
		ChallengeManager.get().settings().dropSeed = random.nextLong();
		ChallengeManager.get().rebuildDropMap();
		ChallengeManager.get().save();
		if (!ChallengeManager.get().isRunning()) {
			ChallengeManager.get().start(server);
		}
		ChallengeManager.broadcast(server, Component.literal("Mob Army Battle – Vorhersage! Erst " + s().predEquipMinutes
				+ " Minuten ausrüsten, dann " + s().predRounds + " Runden in der Arena.").withStyle(ChatFormatting.GOLD));
		return null;
	}

	public void stop(MinecraftServer server) {
		clearMobs(server);
		for (Map.Entry<UUID, ArenaBuilder.Arena> entry : arenas.entrySet()) {
			ServerLevel level = levelOf(server, entry.getKey());
			if (level != null) {
				setForced(level, entry.getValue(), false);
				ArenaBuilder.remove(level, entry.getValue());
			}
		}
		if (active()) {
			setRules(server, true);
		}
		phase = END;
		arenas.clear();
		slots.clear();
		predictions.clear();
		kills.clear();
		respawnAt.clear();
		hideBars(server);
	}

	public void skip(MinecraftServer server) {
		switch (phase) {
			case EQUIP -> startPredict(server);
			case PREDICT -> startRound(server);
			case ROUND -> endRound(server);
			default -> {
			}
		}
	}

	private void giveKit(MinecraftServer server, ServerPlayer player) {
		var enchantments = server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
		for (String id : new String[] {"diamond_pickaxe", "diamond_axe", "diamond_shovel"}) {
			ItemStack tool = new ItemStack(item(id));
			tool.enchant(enchantments.getOrThrow(Enchantments.EFFICIENCY), 5);
			player.getInventory().add(tool);
		}
	}

	// ------------------------------------------------------------------
	// Ablauf
	// ------------------------------------------------------------------

	public void tick(MinecraftServer server) {
		if (!active()) {
			return;
		}
		tick++;
		if (tick % 10 == 0) {
			keepInOwnWorlds(server);
		}
		if (ChallengeManager.get().isEnded()) {
			stop(server);
			return;
		}
		boolean running = ChallengeManager.get().isRunning();
		switch (phase) {
			case EQUIP -> {
				if (running) {
					ticksLeft--;
				}
				if (tick % 20 == 0) {
					for (ServerPlayer player : players(server)) {
						bar(server, player, Component.literal("Ausrüsten: " + ArmyBattle.time((int) ticksLeft)).withStyle(ChatFormatting.GOLD),
								(int) (ticksLeft / 20), s().predEquipMinutes * 60, BossEvent.BossBarColor.YELLOW);
					}
				}
				if (ticksLeft <= 0) {
					startPredict(server);
				}
			}
			case PREDICT -> {
				ticksLeft--;
				if (tick % 20 == 0) {
					for (ServerPlayer player : players(server)) {
						Integer tip = predictions.get(player.getUUID());
						bar(server, player, Component.literal("Tippe: Wie viele ").withStyle(ChatFormatting.LIGHT_PURPLE)
								.append(currentMob.getDescription().copy().withStyle(ChatFormatting.AQUA))
								.append(Component.literal(" schaffst du? " + (tip == null ? "(/tipp <zahl>)" : "Dein Tipp: " + tip)
										+ "  ·  " + ArmyBattle.time((int) ticksLeft)).withStyle(ChatFormatting.WHITE)),
								(int) (ticksLeft / 20), PREDICT_TICKS / 20, BossEvent.BossBarColor.PURPLE);
					}
				}
				boolean allTipped = true;
				for (ServerPlayer player : players(server)) {
					if (!predictions.containsKey(player.getUUID())) {
						allTipped = false;
					}
				}
				if (ticksLeft <= 0 || allTipped) {
					startRound(server);
				}
			}
			case ROUND -> {
				ticksLeft--;
				tickRound(server);
				if (ticksLeft <= 0) {
					endRound(server);
				}
			}
			default -> {
			}
		}
	}

	private void startPredict(MinecraftServer server) {
		round++;
		if (round > s().predRounds) {
			finish(server);
			return;
		}
		if (round == 1) {
			buildArenas(server);
		}
		List<String> pool = new ArrayList<>();
		for (String id : MOB_POOL) {
			if (!usedTypes.contains(id) && BuiltInRegistries.ENTITY_TYPE.containsKey(Identifier.withDefaultNamespace(id))) {
				pool.add(id);
			}
		}
		if (pool.isEmpty()) {
			usedTypes.clear();
			pool.add("zombie");
		}
		String id = pool.get(random.nextInt(pool.size()));
		usedTypes.add(id);
		currentMob = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace(id));
		phase = PREDICT;
		ticksLeft = PREDICT_TICKS;
		predictions.clear();
		kills.clear();
		for (ServerPlayer player : players(server)) {
			toArena(server, player);
			title(player, Component.literal("Runde " + round + ": ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
					.append(currentMob.getDescription().copy().withStyle(ChatFormatting.AQUA)),
					Component.literal("Wie viele schaffst du in " + s().predRoundMinutes + " Minuten?").withStyle(ChatFormatting.YELLOW));
			openTipGui(player);
		}
		ChallengeManager.broadcast(server, Component.literal("Runde " + round + "/" + s().predRounds + ": ").withStyle(ChatFormatting.GOLD)
				.append(currentMob.getDescription().copy().withStyle(ChatFormatting.AQUA))
				.append(Component.literal(" – gebt euren Tipp ab (30 Sekunden). Schaffst du ihn: + Tipp, sonst: − Tipp.").withStyle(ChatFormatting.GRAY)));
	}

	private void startRound(MinecraftServer server) {
		phase = ROUND;
		ticksLeft = s().predRoundMinutes * 60L * 20L;
		for (ServerPlayer player : players(server)) {
			predictions.putIfAbsent(player.getUUID(), 0);
			player.closeContainer();
			kills.put(player.getUUID(), 0);
			title(player, Component.literal("Los!").withStyle(ChatFormatting.RED, ChatFormatting.BOLD),
					Component.literal("Dein Tipp: " + predictions.get(player.getUUID())).withStyle(ChatFormatting.YELLOW));
		}
	}

	private void tickRound(MinecraftServer server) {
		for (ServerPlayer player : players(server)) {
			ArenaBuilder.Arena arena = arenas.get(player.getUUID());
			ServerLevel level = levelOf(server, player.getUUID());
			if (arena == null || level == null) {
				continue;
			}
			// Respawn nach dem Tod
			Long at = respawnAt.get(player.getUUID());
			if (at != null && at <= tick) {
				respawnAt.remove(player.getUUID());
				player.setGameMode(GameType.SURVIVAL);
				toArena(server, player);
			}
			if (tick % 20 == 0) {
				// immer ein paar Mobs da
				int alive = 0;
				for (Map.Entry<UUID, UUID> entry : new ArrayList<>(mobOwner.entrySet())) {
					if (!entry.getValue().equals(player.getUUID())) {
						continue;
					}
					Entity mob = level.getEntity(entry.getKey());
					if (mob == null || !mob.isAlive()) {
						if (mob != null || level.hasChunk(arena.center().getX() >> 4, arena.center().getZ() >> 4)) {
							mobOwner.remove(entry.getKey());
						}
						continue;
					}
					alive++;
					if (!arena.contains(mob.getX(), mob.getY(), mob.getZ())) {
						BlockPos p = arena.mobSpawns().get(random.nextInt(arena.mobSpawns().size()));
						mob.teleportTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
					}
					if (mob instanceof Mob m && (m.getTarget() == null || !m.getTarget().isAlive()) && !player.isSpectator()) {
						m.setTarget(player);
					}
				}
				if (alive < MAX_ALIVE) {
					spawn(level, arena, player);
				}
				int k = kills.getOrDefault(player.getUUID(), 0);
				int tip = predictions.getOrDefault(player.getUUID(), 0);
				bar(server, player, Component.literal("Runde " + round + ": ").withStyle(ChatFormatting.GOLD)
						.append(currentMob.getDescription().copy().withStyle(ChatFormatting.AQUA))
						.append(Component.literal("  " + k + " / " + tip + (k >= tip ? " ✔" : "") + "  ·  " + points.getOrDefault(player.getUUID(), 0)
								+ " Punkte  ·  " + ArmyBattle.time((int) ticksLeft)).withStyle(k >= tip ? ChatFormatting.GREEN : ChatFormatting.WHITE)),
						(int) (ticksLeft / 20), s().predRoundMinutes * 60, BossEvent.BossBarColor.RED);
			}
		}
	}

	private void spawn(ServerLevel level, ArenaBuilder.Arena arena, ServerPlayer owner) {
		Entity entity = currentMob.create(level, EntitySpawnReason.MOB_SUMMONED);
		if (entity == null) {
			return;
		}
		BlockPos pos = arena.mobSpawns().get(random.nextInt(arena.mobSpawns().size()));
		entity.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
		if (entity instanceof Mob mob) {
			mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), EntitySpawnReason.MOB_SUMMONED, null);
			mob.setPersistenceRequired();
			mob.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE, -1, 0, true, false, false));
		}
		mobOwner.put(entity.getUUID(), owner.getUUID());
		level.addFreshEntity(entity);
		if (entity instanceof Mob mob) {
			mob.setTarget(owner);
		}
	}

	private void endRound(MinecraftServer server) {
		clearMobs(server);
		ChallengeManager.broadcast(server, Component.literal("Runde " + round + " vorbei – ").withStyle(ChatFormatting.GOLD)
				.append(currentMob.getDescription().copy().withStyle(ChatFormatting.AQUA)));
		for (ServerPlayer player : players(server)) {
			int k = kills.getOrDefault(player.getUUID(), 0);
			int tip = predictions.getOrDefault(player.getUUID(), 0);
			int change = k >= tip ? tip : -tip;
			int total = points.merge(player.getUUID(), change, Integer::sum);
			ChallengeManager.broadcast(server, Component.literal("  " + player.getName().getString() + ": " + k + " von " + tip + " getippt → ")
					.withStyle(ChatFormatting.GRAY)
					.append(Component.literal((change >= 0 ? "+" : "") + change).withStyle(change >= 0 ? ChatFormatting.GREEN : ChatFormatting.RED))
					.append(Component.literal("  (" + total + " Punkte)").withStyle(ChatFormatting.WHITE)));
		}
		startPredict(server);
	}

	private void finish(MinecraftServer server) {
		List<Map.Entry<UUID, Integer>> ranking = new ArrayList<>(points.entrySet());
		ranking.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
		ChallengeManager.broadcast(server, Component.literal("Vorhersage – Endstand:").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
		for (int i = 0; i < ranking.size(); i++) {
			ChallengeManager.broadcast(server, Component.literal((i + 1) + ". " + names.getOrDefault(ranking.get(i).getKey(), "?") + " – "
					+ ranking.get(i).getValue() + " Punkte").withStyle(i == 0 ? ChatFormatting.GOLD : ChatFormatting.WHITE));
		}
		String winner = "Niemand";
		if (!ranking.isEmpty()) {
			int best = ranking.get(0).getValue();
			List<String> top = new ArrayList<>();
			for (Map.Entry<UUID, Integer> entry : ranking) {
				if (entry.getValue() == best) {
					top.add(names.getOrDefault(entry.getKey(), "?"));
				}
			}
			winner = String.join(" & ", top) + " mit " + best + " Punkten";
		}
		// alle zurück zum Spawn
		for (ServerPlayer player : players(server)) {
			ArmyBattle.get().toSpawn(server, player);
		}
		stop(server);
		ChallengeManager.get().win(server, "Vorhersage gewonnen: " + winner);
	}

	// ------------------------------------------------------------------
	// Tipp-Eingabe
	// ------------------------------------------------------------------

	public void openTipGui(ServerPlayer player) {
		if (!PREDICT.equals(phase)) {
			return;
		}
		AnvilInputGui gui = new AnvilInputGui(player, false) {
			@Override
			public void onInput(String input) {
				super.onInput(input);
				updateConfirm(this);
			}
		};
		gui.setTitle(Component.literal("Wie viele " + currentMob.getDescription().getString() + "?"));
		gui.setDefaultInputValue("");
		updateConfirm(gui);
		gui.open();
	}

	private void updateConfirm(AnvilInputGui gui) {
		Integer value = parse(gui.getInput());
		gui.setSlot(2, new GuiElementBuilder(item(value == null ? "barrier" : "lime_concrete"))
				.setName(Component.literal(value == null ? "Zahl eingeben (0–999)" : "Tipp abgeben: " + value)
						.withStyle(value == null ? ChatFormatting.RED : ChatFormatting.GREEN))
				.setCallback((index, type, action, g) -> {
					Integer v = parse(gui.getInput());
					if (v != null) {
						setTip(gui.getPlayer(), v);
						gui.close();
					}
				})
				.build());
	}

	private static Integer parse(String input) {
		if (input == null) {
			return null;
		}
		try {
			int v = Integer.parseInt(input.trim());
			return v >= 0 && v <= 999 ? v : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Tipp setzen (auch per /tipp <zahl>) */
	public String setTip(ServerPlayer player, int value) {
		if (!PREDICT.equals(phase)) {
			return "Gerade kann nicht getippt werden.";
		}
		if (!slots.containsKey(player.getUUID())) {
			return "Du spielst nicht mit.";
		}
		predictions.put(player.getUUID(), value);
		player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("Dein Tipp: " + value).withStyle(ChatFormatting.GREEN)));
		return null;
	}

	// ------------------------------------------------------------------
	// Ereignisse
	// ------------------------------------------------------------------

	public void onEntityDeath(LivingEntity entity, DamageSource source) {
		if (!ROUND.equals(phase)) {
			return;
		}
		UUID owner = mobOwner.remove(entity.getUUID());
		if (owner == null) {
			return;
		}
		Entity killer = source.getEntity();
		if (!(killer instanceof ServerPlayer)) {
			killer = entity.getKillCredit();
		}
		// Gezählt wird für den Spieler, in dessen Arena das Mob war
		if (killer instanceof ServerPlayer player && player.getUUID().equals(owner)) {
			int k = kills.merge(owner, 1, Integer::sum);
			player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("+1  (" + k + " / "
					+ predictions.getOrDefault(owner, 0) + ")").withStyle(ChatFormatting.GREEN)));
		}
	}

	public void onRespawn(ServerPlayer player) {
		if (!slots.containsKey(player.getUUID())) {
			return;
		}
		MinecraftServer server = player.level().getServer();
		if (server == null) {
			return;
		}
		if (ROUND.equals(phase) || PREDICT.equals(phase)) {
			respawnAt.put(player.getUUID(), tick + RESPAWN_DELAY);
			player.setGameMode(GameType.SPECTATOR);
			toArena(server, player);
			player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("In 10 Sekunden geht's weiter").withStyle(ChatFormatting.GRAY)));
		}
	}

	// ------------------------------------------------------------------
	// Welten & Arenen
	// ------------------------------------------------------------------

	private void buildArenas(MinecraftServer server) {
		setRules(server, false);
		List<String> problems = new ArrayList<>();
		for (Map.Entry<UUID, Integer> entry : slots.entrySet()) {
			ServerLevel level = server.getLevel(ParallelWorlds.WORLDS.get(entry.getValue()));
			if (level == null) {
				continue;
			}
			ArenaBuilder.Arena arena = ArenaBuilder.build(level, s().armyArena, problems);
			// Reste entfernen
			net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(arena.min().getX() - 8, arena.min().getY() - 8,
					arena.min().getZ() - 8, arena.max().getX() + 8, level.getMaxY(), arena.max().getZ() + 8);
			for (Entity old : level.getEntitiesOfClass(Entity.class, box, e -> !(e instanceof net.minecraft.world.entity.player.Player))) {
				old.discard();
			}
			setForced(level, arena, true);
			arenas.put(entry.getKey(), arena);
		}
		if (!problems.isEmpty()) {
			ChallengeManager.broadcast(server, Component.literal(problems.get(0)).withStyle(ChatFormatting.RED));
		}
	}

	private void toArena(MinecraftServer server, ServerPlayer player) {
		ArenaBuilder.Arena arena = arenas.get(player.getUUID());
		ServerLevel level = levelOf(server, player.getUUID());
		if (arena == null || level == null) {
			return;
		}
		BlockPos pos = arena.playerSpawns().get(random.nextInt(arena.playerSpawns().size()));
		player.teleportTo(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, Set.of(), player.getYRot(), 0, true);
	}

	private void keepInOwnWorlds(MinecraftServer server) {
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			Integer slot = slots.get(player.getUUID());
			if (slot == null || !player.isAlive()) {
				continue;
			}
			ResourceKey<Level> key = player.level().dimension();
			int other = ParallelWorlds.slotOf(key);
			boolean wrong = key.equals(Level.OVERWORLD) || key.equals(Level.NETHER) || key.equals(Level.END) || (other >= 0 && other != slot);
			if (!wrong) {
				continue;
			}
			if (!EQUIP.equals(phase)) {
				toArena(server, player);
				continue;
			}
			boolean nether = key.equals(Level.NETHER) || ParallelWorlds.NETHERS.contains(key);
			ServerLevel level = server.getLevel(nether ? ParallelWorlds.NETHERS.get(slot) : ParallelWorlds.WORLDS.get(slot));
			if (level == null) {
				continue;
			}
			if (key.equals(Level.END)) {
				BlockPos spawn = server.overworld().getRespawnData().pos();
				player.teleportTo(level, spawn.getX() + 0.5, ArmyBattle.safeY(level, spawn.getX(), spawn.getZ()), spawn.getZ() + 0.5,
						Set.of(), player.getYRot(), player.getXRot(), true);
			} else {
				player.teleportTo(level, player.getX(), player.getY(), player.getZ(), Set.of(), player.getYRot(), player.getXRot(), true);
			}
		}
	}

	private ServerLevel levelOf(MinecraftServer server, UUID player) {
		Integer slot = slots.get(player);
		return slot == null ? null : server.getLevel(ParallelWorlds.WORLDS.get(slot));
	}

	private static void setForced(ServerLevel level, ArenaBuilder.Arena arena, boolean forced) {
		for (int cx = arena.min().getX() >> 4; cx <= arena.max().getX() >> 4; cx++) {
			for (int cz = arena.min().getZ() >> 4; cz <= arena.max().getZ() >> 4; cz++) {
				level.setChunkForced(cx, cz, forced);
			}
		}
	}

	/** Im Arena-Teil: Inventar behalten, keine normalen Spawns, nichts kaputt, immer Tag */
	private void setRules(MinecraftServer server, boolean normal) {
		for (int slot : new HashSet<>(slots.values())) {
			ServerLevel level = server.getLevel(ParallelWorlds.WORLDS.get(slot));
			if (level == null) {
				continue;
			}
			var source = server.createCommandSourceStack().withLevel(level).withSuppressedOutput();
			server.getCommands().performPrefixedCommand(source, "gamerule minecraft:keep_inventory " + !normal);
			server.getCommands().performPrefixedCommand(source, "gamerule minecraft:mob_griefing " + normal);
			server.getCommands().performPrefixedCommand(source, "gamerule minecraft:spawn_mobs " + normal);
			server.getCommands().performPrefixedCommand(source, "gamerule minecraft:advance_time " + normal);
			if (!normal) {
				server.getCommands().performPrefixedCommand(source, "time set noon");
			}
		}
	}

	/** Im Arena-Teil darf nichts abgebaut werden */
	public boolean allowBreak(Level level, net.minecraft.world.entity.player.Player player, BlockPos pos) {
		if (EQUIP.equals(phase) || !active() || player.isCreative()) {
			return true;
		}
		ArenaBuilder.Arena arena = arenas.get(player.getUUID());
		return arena == null || !arena.contains(pos.getX(), pos.getY(), pos.getZ());
	}

	public boolean protectsBlocks(Level level) {
		return active() && !EQUIP.equals(phase) && ParallelWorlds.slotOf(level.dimension()) >= 0;
	}

	private void clearMobs(MinecraftServer server) {
		for (Map.Entry<UUID, UUID> entry : mobOwner.entrySet()) {
			ServerLevel level = levelOf(server, entry.getValue());
			Entity mob = level == null ? null : level.getEntity(entry.getKey());
			if (mob != null) {
				mob.discard();
			}
		}
		mobOwner.clear();
	}

	// ------------------------------------------------------------------
	// Anzeige
	// ------------------------------------------------------------------

	private List<ServerPlayer> players(MinecraftServer server) {
		List<ServerPlayer> list = new ArrayList<>();
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (slots.containsKey(player.getUUID())) {
				list.add(player);
			}
		}
		return list;
	}

	private void bar(MinecraftServer server, ServerPlayer player, Component text, int value, int max, BossEvent.BossBarColor color) {
		TeamBars.show(server, "predict_" + player.getUUID().toString().substring(0, 8), text, value, max, color, List.of(player));
	}

	private void hideBars(MinecraftServer server) {
		for (UUID uuid : names.keySet()) {
			TeamBars.hide(server, "predict_" + uuid.toString().substring(0, 8));
		}
	}

	private static void title(ServerPlayer player, Component title, Component subtitle) {
		player.connection.send(new ClientboundSetTitlesAnimationPacket(5, 50, 10));
		player.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
		player.connection.send(new ClientboundSetTitleTextPacket(title));
	}

	private static Item item(String id) {
		return BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(id));
	}
}
