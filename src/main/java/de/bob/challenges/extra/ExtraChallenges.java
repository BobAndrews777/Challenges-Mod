package de.bob.challenges.extra;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import de.bob.challenges.ChallengeManager;
import de.bob.challenges.ChallengeSettings;
import de.bob.challenges.army.ArmyBattle;
import de.bob.challenges.mobs.MobChallenge;

/**
 * Kleinere Challenges:
 * Block-Verschwinden, Laufspur-Löcher, Chunk-Mob, Craft-Mob, Snake, Kill-Effekt, Hit-Tausch, Tick-Uhr.
 */
public final class ExtraChallenges {
	private static final ExtraChallenges INSTANCE = new ExtraChallenges();
	/** Laufspur: Boden verschwindet nach 5–7 Sekunden */
	private static final int WALK_DELAY_MIN = 100;
	private static final int WALK_DELAY_MAX = 140;
	private static final String[] SNAKE_COLORS = {"red", "blue", "lime", "yellow", "purple", "orange", "cyan", "magenta"};
	private static final int[] TICK_RATES = {20, 100, 5};
	private static final String[] TICK_NAMES = {"Normal", "Ganz schnell", "Ganz langsam"};

	private final Random random = new Random();
	private long tick;

	// Block-Verschwinden
	private final Map<UUID, Block> lastBlock = new HashMap<>();
	private final Set<Block> vanished = new HashSet<>();
	private boolean vanishedLoaded;
	private final Map<ResourceKey<Level>, Set<Long>> loadedChunks = new HashMap<>();
	private final Deque<Object[]> chunkQueue = new ArrayDeque<>();

	// Laufspur
	/** Bereits markierte Säulen (Welt|x|z) */
	private final Set<String> walkKeys = new HashSet<>();
	/** Wartende Säulen, nach Ablaufzeit sortiert */
	private final java.util.PriorityQueue<WalkColumn> walkQueue = new java.util.PriorityQueue<>(
			(a, b) -> Long.compare(a.due(), b.due()));
	private long walkCounter;
	private boolean walkEntities;

	// Chunk-Mob
	private final Map<UUID, ChunkLock> locks = new HashMap<>();
	private final Map<UUID, Long> lastChunk = new HashMap<>();
	private List<EntityType<?>> mobTypes;

	// Craft-Mob
	private final Map<UUID, Long> lastCraft = new HashMap<>();

	// Snake
	/** Spurpunkte (alle ~0,25 Blöcke) nach Block-Zelle sortiert, für die Kreuzungs-Prüfung */
	private final Map<String, List<SnakePoint>> snakeGrid = new HashMap<>();
	private final java.util.ArrayDeque<SnakePoint> snakeOrder = new java.util.ArrayDeque<>();
	/** Start des aktuellen Spur-Stücks pro Spieler */
	private final Map<UUID, net.minecraft.world.phys.Vec3> snakeStart = new HashMap<>();
	private final Map<UUID, net.minecraft.world.phys.Vec3> snakeLast = new HashMap<>();
	private final Map<UUID, Integer> snakeIdle = new HashMap<>();
	private boolean snakeEntities;

	// Kill-Effekt
	private final Map<UUID, List<int[]>> gainedEffects = new HashMap<>();
	private List<Holder<MobEffect>> effects;

	// Hit-Tausch
	private final Map<UUID, Long> lastSwap = new HashMap<>();

	// Tick-Uhr
	private int tickRateIndex;
	private boolean tickRateChanged;

	private record WalkColumn(long due, String key, ResourceKey<Level> level, int x, int top, int z, long mark) {
	}

	private record ChunkLock(ResourceKey<Level> level, int chunkX, int chunkZ, UUID mob) {
	}

	private record SnakePoint(ResourceKey<Level> level, double x, double y, double z, long born, long until, UUID owner, String cell) {
	}

	public static ExtraChallenges get() {
		return INSTANCE;
	}

	private static ChallengeSettings s() {
		return ChallengeManager.get().settings();
	}

	private static boolean running() {
		return ChallengeManager.get().isRunning() && !ChallengeManager.get().isEnded();
	}

	/** Neue Runde (Timer-Reset): alles zurücksetzen */
	public void reset(MinecraftServer server) {
		clearSnake(server);
		vanished.clear();
		s().vanishedBlocks.clear();
		chunkQueue.clear();
		clearWalk(server);
		locks.clear();
		lastChunk.clear();
		lastBlock.clear();
		gainedEffects.clear();
		snakeStart.clear();
		snakeLast.clear();
		setTickRate(server, 0);
	}

	// ------------------------------------------------------------------
	// Tick
	// ------------------------------------------------------------------

	public void tick(MinecraftServer server) {
		tick++;
		if (!vanishedLoaded) {
			vanishedLoaded = true;
			for (String id : s().vanishedBlocks) {
				Identifier key = Identifier.tryParse(id);
				if (key != null && BuiltInRegistries.BLOCK.containsKey(key)) {
					vanished.add(BuiltInRegistries.BLOCK.getValue(key));
				}
			}
		}
		processChunkQueue(server);
		// Pause: Leben regeneriert sich
		if (!ChallengeManager.get().isRunning() && tick % 20 == 0) {
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				if (player.isAlive() && !player.isSpectator() && player.getHealth() < player.getMaxHealth()) {
					player.heal(1.0f);
				}
			}
		}
		if (!s().extraTickClock && tickRateChanged) {
			setTickRate(server, 0);
		}
		if (!running()) {
			return;
		}
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (!player.isAlive() || player.isSpectator()) {
				continue;
			}
			if (s().extraBlockVanish) {
				tickBlockVanish(server, player);
			}
			if (s().extraWalkDecay) {
				tickWalk(player);
			}
			if (s().extraChunkMob) {
				tickChunkMob(player);
			} else {
				locks.clear();
			}
			if (s().extraSnake) {
				tickSnake(server, player);
			}
			if (s().extraTickClock && tick % 40 == 0) {
				TickClock.giveIfMissing(player);
			}
			applySpeed(player, s().extraTickClock && tickRateIndex == 1);
		}
		if (s().extraWalkDecay) {
			processWalkColumns(server);
		} else if (!walkKeys.isEmpty() || walkEntities) {
			clearWalk(server);
		}
		if (tick % 20 == 0) {
			expireSnake(server, !s().extraSnake);
		}
	}

	// ------------------------------------------------------------------
	// 1. Block verlassen = dieser Block verschwindet überall
	// ------------------------------------------------------------------

	private void tickBlockVanish(MinecraftServer server, ServerPlayer player) {
		if (!player.onGround()) {
			return;
		}
		BlockState below = player.level().getBlockState(player.blockPosition().below());
		Block block = below.getBlock();
		if (below.isAir() || !below.getFluidState().isEmpty() || block == ignored("barrier")) {
			return;
		}
		Block previous = lastBlock.put(player.getUUID(), block);
		if (previous != null && previous != block && !vanished.contains(previous)) {
			vanished.add(previous);
			s().vanishedBlocks.add(BuiltInRegistries.BLOCK.getKey(previous).toString());
			ChallengeManager.get().save();
			ChallengeManager.broadcast(server, Component.literal(player.getName().getString() + " hat ").withStyle(ChatFormatting.GRAY)
					.append(previous.getName().copy().withStyle(ChatFormatting.RED))
					.append(Component.literal(" verlassen – alle verschwinden!").withStyle(ChatFormatting.GRAY)));
			// Chunks in der Nähe der Spieler zuerst – dort sieht man es sofort
			List<Object[]> list = new ArrayList<>();
			for (ServerLevel level : server.getAllLevels()) {
				List<ServerPlayer> here = level.players();
				for (long chunk : loadedChunks.getOrDefault(level.dimension(), Set.of())) {
					double best = Double.MAX_VALUE;
					for (ServerPlayer p : here) {
						double dx = (unpackX(chunk) * 16 + 8) - p.getX();
						double dz = (unpackZ(chunk) * 16 + 8) - p.getZ();
						best = Math.min(best, dx * dx + dz * dz);
					}
					list.add(new Object[] {level.dimension(), chunk, best});
				}
			}
			list.sort((a, b) -> Double.compare((Double) a[2], (Double) b[2]));
			for (Object[] entry : list) {
				chunkQueue.add(new Object[] {entry[0], entry[1]});
			}
		}
	}

	private static long pack(int x, int z) {
		return ((long) x << 32) | (z & 0xFFFFFFFFL);
	}

	private static int unpackX(long packed) {
		return (int) (packed >> 32);
	}

	private static int unpackZ(long packed) {
		return (int) packed;
	}

	private static Block ignored(String id) {
		return BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(id));
	}

	public void onChunkLoad(ServerLevel level, LevelChunk chunk) {
		loadedChunks.computeIfAbsent(level.dimension(), k -> new HashSet<>()).add(pack(chunk.getPos().x(), chunk.getPos().z()));
		if (!vanished.isEmpty() && s().extraBlockVanish) {
			chunkQueue.add(new Object[] {level.dimension(), pack(chunk.getPos().x(), chunk.getPos().z())});
		}
	}

	public void onChunkUnload(ServerLevel level, LevelChunk chunk) {
		Set<Long> set = loadedChunks.get(level.dimension());
		if (set != null) {
			set.remove(pack(chunk.getPos().x(), chunk.getPos().z()));
		}
	}

	@SuppressWarnings("unchecked")
	private void processChunkQueue(MinecraftServer server) {
		if (chunkQueue.isEmpty()) {
			return;
		}
		if (vanished.isEmpty() || !s().extraBlockVanish) {
			chunkQueue.clear();
			return;
		}
		BlockState air = ignored("air").defaultBlockState();
		long deadline = System.nanoTime() + 20_000_000L;   // bis zu 20 ms pro Tick
		while (!chunkQueue.isEmpty() && System.nanoTime() < deadline) {
			Object[] entry = chunkQueue.poll();
			ServerLevel level = server.getLevel((ResourceKey<Level>) entry[0]);
			if (level == null) {
				continue;
			}
			long packed = (Long) entry[1];
			int cx = unpackX(packed);
			int cz = unpackZ(packed);
			LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
			if (chunk == null) {
				continue;
			}
			LevelChunkSection[] sections = chunk.getSections();
			for (int i = 0; i < sections.length; i++) {
				LevelChunkSection section = sections[i];
				if (section == null || section.hasOnlyAir() || !section.maybeHas(state -> vanished.contains(state.getBlock()))) {
					continue;
				}
				int baseY = chunk.getSectionYFromSectionIndex(i) * 16;
				for (int y = 0; y < 16; y++) {
					for (int z = 0; z < 16; z++) {
						for (int x = 0; x < 16; x++) {
							if (vanished.contains(section.getBlockState(x, y, z).getBlock())) {
								level.setBlock(new BlockPos(cx * 16 + x, baseY + y, cz * 16 + z), air, 2);
							}
						}
					}
				}
			}
		}
	}

	// ------------------------------------------------------------------
	// 2. Gelaufene Blöcke + Säule darunter verschwinden
	// ------------------------------------------------------------------

	private void tickWalk(ServerPlayer player) {
		if (!player.onGround()) {
			return;
		}
		BlockPos below = player.blockPosition().below();
		if (player.level().getBlockState(below).isAir()) {
			return;
		}
		ServerLevel level = player.level();
		String key = level.dimension().identifier() + "|" + below.getX() + "|" + below.getZ();
		if (walkKeys.contains(key)) {
			return;
		}
		BlockPos feet = player.blockPosition();
		// Dünne Blöcke, in denen man steht (Schneeschicht, Teppich …), gehören mit dazu
		int top = level.getBlockState(feet).isAir() ? below.getY() : feet.getY();
		long due = tick + WALK_DELAY_MIN + random.nextInt(WALK_DELAY_MAX - WALK_DELAY_MIN + 1);
		long mark = ++walkCounter;
		walkKeys.add(key);
		walkQueue.add(new WalkColumn(due, key, level.dimension(), below.getX(), top, below.getZ(), mark));
		// Sichtbar machen, wo schon jemand war: Block rötlich überziehen (kein Block wird ersetzt).
		// Der Display steht im Luftblock darüber und wird nach unten verschoben, damit er dessen Licht bekommt
		// und nicht schwarz aussieht.
		MinecraftServer server = level.getServer();
		if (server != null) {
			String command = String.format(java.util.Locale.ROOT,
					"summon minecraft:block_display %d %d %d {Tags:[\"cwalk\",\"cwalk_%d\"],block_state:%s,"
							+ "transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],"
							+ "translation:[-0.002f,-1.002f,-0.002f],scale:[1.004f,1.004f,1.004f]}}",
					below.getX(), below.getY() + 1, below.getZ(), mark, blockStateNbt("red_stained_glass"));
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
			walkEntities = true;
		}
	}

	private void processWalkColumns(MinecraftServer server) {
		int done = 0;
		BlockState air = ignored("air").defaultBlockState();
		while (!walkQueue.isEmpty() && walkQueue.peek().due() <= tick && done < 30) {
			WalkColumn column = walkQueue.poll();
			walkKeys.remove(column.key());
			done++;
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
					"kill @e[type=minecraft:block_display,tag=cwalk_" + column.mark() + "]");
			ServerLevel level = server.getLevel(column.level());
			if (level == null) {
				continue;
			}
			for (int y = column.top(); y >= level.getMinY(); y--) {
				BlockPos pos = new BlockPos(column.x(), y, column.z());
				if (!level.getBlockState(pos).isAir()) {
					level.setBlock(pos, air, 2);
				}
			}
		}
	}

	private void clearWalk(MinecraftServer server) {
		walkKeys.clear();
		walkQueue.clear();
		if (server != null && walkEntities) {
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
					"kill @e[type=minecraft:block_display,tag=cwalk]");
			walkEntities = false;
		}
	}

	// ------------------------------------------------------------------
	// 3. Neuer Chunk = Zufalls-Mob, eingesperrt bis es weg ist
	// ------------------------------------------------------------------

	private void tickChunkMob(ServerPlayer player) {
		ServerLevel level = player.level();
		ChunkLock lock = locks.get(player.getUUID());
		if (lock != null) {
			Entity mob = level.getEntity(lock.mob());
			if (!lock.level().equals(level.dimension()) || mob == null || !mob.isAlive() || mob.isRemoved()) {
				locks.remove(player.getUUID());
				lastChunk.put(player.getUUID(), pack(player.getBlockX() >> 4, player.getBlockZ() >> 4));
				player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("Frei! Du kannst den Chunk verlassen.").withStyle(ChatFormatting.GREEN)));
				return;
			}
			int minX = lock.chunkX() * 16;
			int minZ = lock.chunkZ() * 16;
			// Das Mob darf den Chunk auch nicht verlassen
			double mx = Math.max(minX + 0.5, Math.min(minX + 15.5, mob.getX()));
			double mz = Math.max(minZ + 0.5, Math.min(minZ + 15.5, mob.getZ()));
			if (mx != mob.getX() || mz != mob.getZ()) {
				mob.teleportTo(mx, mob.getY(), mz);
				mob.setDeltaMovement(0, mob.getDeltaMovement().y, 0);
			}
			double x = Math.max(minX + 0.3, Math.min(minX + 15.7, player.getX()));
			double z = Math.max(minZ + 0.3, Math.min(minZ + 15.7, player.getZ()));
			if (x != player.getX() || z != player.getZ()) {
				player.teleportTo(x, player.getY(), z);
				player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("Erst das Mob loswerden!").withStyle(ChatFormatting.RED)));
			}
			return;
		}
		long chunk = pack(player.getBlockX() >> 4, player.getBlockZ() >> 4);
		Long previous = lastChunk.put(player.getUUID(), chunk);
		if (previous == null || previous == chunk) {
			return;
		}
		Mob mob = spawnRandomMob(level, player, nearby(player));
		if (mob != null) {
			locks.put(player.getUUID(), new ChunkLock(level.dimension(), unpackX(chunk), unpackZ(chunk), mob.getUUID()));
			player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("Neuer Chunk: ").withStyle(ChatFormatting.GOLD)
					.append(mob.getType().getDescription().copy().withStyle(ChatFormatting.RED))
					.append(Component.literal(" – du bist eingesperrt!").withStyle(ChatFormatting.GOLD))));
		}
	}

	private BlockPos nearby(ServerPlayer player) {
		ServerLevel level = player.level();
		BlockPos base = player.blockPosition();
		for (int attempt = 0; attempt < 8; attempt++) {
			BlockPos pos = base.offset(random.nextInt(7) - 3, 0, random.nextInt(7) - 3);
			if (level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir()) {
				return pos;
			}
		}
		return base;
	}

	/** Zufälliges Mob (vom Huhn bis zum Wither, ohne Enderdrache) */
	Mob spawnRandomMob(ServerLevel level, Player near, BlockPos pos) {
		List<EntityType<?>> types = mobTypes(level);
		if (types.isEmpty()) {
			return null;
		}
		for (int attempt = 0; attempt < 5; attempt++) {
			EntityType<?> type = types.get(random.nextInt(types.size()));
			Entity entity = type.create(level, EntitySpawnReason.MOB_SUMMONED);
			if (!(entity instanceof Mob mob)) {
				if (entity != null) {
					entity.discard();
				}
				continue;
			}
			mob.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
			mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), EntitySpawnReason.MOB_SUMMONED, null);
			level.addFreshEntity(mob);
			return mob;
		}
		return null;
	}

	private List<EntityType<?>> mobTypes(ServerLevel level) {
		if (mobTypes == null) {
			mobTypes = new ArrayList<>();
			for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
				String id = BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath();
				if (id.equals("ender_dragon") || id.equals("player")) {
					continue;
				}
				try {
					Entity test = type.create(level, EntitySpawnReason.MOB_SUMMONED);
					if (test instanceof Mob) {
						mobTypes.add(type);
					}
					if (test != null) {
						test.discard();
					}
				} catch (RuntimeException ignored) {
					// manche Typen lassen sich nicht einfach erzeugen
				}
			}
		}
		return mobTypes;
	}

	// ------------------------------------------------------------------
	// 4. Craften = Zufalls-Mob bei jedem Spieler
	// ------------------------------------------------------------------

	public void onCraft(Player crafter) {
		if (!s().extraCraftMob || !running() || !(crafter instanceof ServerPlayer serverPlayer)) {
			return;
		}
		// Shift-Klick (viele auf einmal) zählt nur einmal
		Long last = lastCraft.put(crafter.getUUID(), tick);
		if (last != null && tick - last < 2) {
			return;
		}
		MinecraftServer server = serverPlayer.level().getServer();
		if (server == null) {
			return;
		}
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (player.isAlive() && !player.isSpectator()) {
				Mob mob = spawnRandomMob(player.level(), player, nearby(player));
				if (mob != null) {
					player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(crafter.getName().getString() + " hat gecraftet: ")
							.withStyle(ChatFormatting.GOLD).append(mob.getType().getDescription().copy().withStyle(ChatFormatting.RED))));
				}
			}
		}
	}

	// ------------------------------------------------------------------
	// 8. Snake: dünne farbige Linie entlang der Füße (auch in der Luft)
	// ------------------------------------------------------------------

	private static final double SNAKE_THICK = 0.25;

	private void tickSnake(MinecraftServer server, ServerPlayer player) {
		ServerLevel level = player.level();
		net.minecraft.world.phys.Vec3 feet = player.position();
		UUID id = player.getUUID();
		net.minecraft.world.phys.Vec3 last = snakeLast.get(id);
		if (last == null || last.distanceTo(feet) > 4) {
			// Neu oder teleportiert: neue Linie beginnen
			snakeStart.put(id, feet);
			snakeLast.put(id, feet);
			return;
		}
		// Kreuzung? Strecke seit dem letzten Tick gegen alle Spurpunkte prüfen
		double moved = last.distanceTo(feet);
		int steps = Math.max(1, (int) Math.ceil(moved / 0.2));
		for (int i = 1; i <= steps; i++) {
			net.minecraft.world.phys.Vec3 p = last.lerp(feet, i / (double) steps);
			if (hitsTrail(level, p, id)) {
				ChallengeManager.broadcast(server, Component.literal(player.getName().getString() + " hat eine Spur gekreuzt!")
						.withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
				snakeStart.clear();
				snakeLast.clear();
				for (ServerPlayer other : server.getPlayerList().getPlayers()) {
					if (other.isAlive() && !other.isSpectator()) {
						other.kill(other.level());
					}
				}
				return;
			}
		}
		snakeLast.put(id, feet);
		net.minecraft.world.phys.Vec3 start = snakeStart.getOrDefault(id, feet);
		double length = start.distanceTo(feet);
		int idle = moved < 0.01 ? snakeIdle.merge(id, 1, Integer::sum) : 0;
		if (moved >= 0.01) {
			snakeIdle.put(id, 0);
		}
		// Stück abschließen, wenn es ~1 Block lang ist, die Richtung knickt oder man stehen bleibt
		if (length >= 0.9 || (length > 0.05 && idle == 4)) {
			addSegment(server, level, player, start, feet);
			snakeStart.put(id, feet);
		}
	}

	private boolean hitsTrail(ServerLevel level, net.minecraft.world.phys.Vec3 p, UUID self) {
		int bx = (int) Math.floor(p.x);
		int by = (int) Math.floor(p.y);
		int bz = (int) Math.floor(p.z);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dy = -1; dy <= 1; dy++) {
				for (int dz = -1; dz <= 1; dz++) {
					List<SnakePoint> points = snakeGrid.get(cell(level.dimension(), bx + dx, by + dy, bz + dz));
					if (points == null) {
						continue;
					}
					for (SnakePoint point : points) {
						if (point.owner().equals(self) && tick - point.born() < 30) {
							continue;   // die eigene, gerade erst gezogene Spur zählt noch nicht
						}
						double ddx = point.x() - p.x;
						double ddz = point.z() - p.z;
						double ddy = point.y() - p.y;
						if (ddx * ddx + ddz * ddz < 0.3 * 0.3 && Math.abs(ddy) < 0.6) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	private static String cell(ResourceKey<Level> level, int x, int y, int z) {
		return level.identifier() + "|" + x + "|" + y + "|" + z;
	}

	private void addSegment(MinecraftServer server, ServerLevel level, ServerPlayer player, net.minecraft.world.phys.Vec3 from,
			net.minecraft.world.phys.Vec3 to) {
		long until = tick + s().snakeSeconds * 20L;
		// Punkte für die Kreuzungs-Prüfung
		double length = from.distanceTo(to);
		int count = Math.max(1, (int) Math.ceil(length / 0.25));
		for (int i = 0; i <= count; i++) {
			net.minecraft.world.phys.Vec3 p = from.lerp(to, i / (double) count);
			String c = cell(level.dimension(), (int) Math.floor(p.x), (int) Math.floor(p.y), (int) Math.floor(p.z));
			SnakePoint point = new SnakePoint(level.dimension(), p.x, p.y, p.z, tick, until, player.getUUID(), c);
			snakeGrid.computeIfAbsent(c, k -> new ArrayList<>()).add(point);
			snakeOrder.add(point);
		}
		// Sichtbare Linie: ein schmaler, gedrehter Block-Display von "from" nach "to"
		double dx = to.x - from.x;
		double dy = to.y - from.y;
		double dz = to.z - from.z;
		double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (len < 0.01) {
			return;
		}
		dx /= len;
		dy /= len;
		dz /= len;
		// Drehung, die die x-Achse auf die Bewegungsrichtung dreht
		double qx = 0;
		double qy = -dz;
		double qz = dy;
		double qw = 1 + dx;
		if (qw < 1e-6) {
			qx = 0;
			qy = 1;
			qz = 0;
			qw = 0;
		}
		double norm = Math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
		qx /= norm;
		qy /= norm;
		qz /= norm;
		qw /= norm;
		// Versatz, damit die Linie mittig auf der Fußlinie liegt (gedreht mitgeführt)
		double[] offset = rotate(qx, qy, qz, qw, 0, -SNAKE_THICK / 2, -SNAKE_THICK / 2);
		String color = snakeColor(server, player);
		long second = until / 20;
		String command = String.format(java.util.Locale.ROOT,
				"summon minecraft:block_display %.3f %.3f %.3f {Tags:[\"csnake\",\"csnake_%d\"],block_state:%s,"
						+ "transformation:{left_rotation:[%.5ff,%.5ff,%.5ff,%.5ff],right_rotation:[0f,0f,0f,1f],translation:[%.4ff,%.4ff,%.4ff],scale:[%.4ff,%.4ff,%.4ff]}}",
				from.x, from.y, from.z, second, blockStateNbt(color + "_concrete"), qx, qy, qz, qw, offset[0], offset[1], offset[2], len + 0.05, SNAKE_THICK, SNAKE_THICK);
		server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
		snakeEntities = true;
	}

	/**
	 * Block-Zustand für Display-NBT. Neuere Versionen lesen {@code id}, ältere {@code Name}. Mit nur einem der
	 * beiden Schlüssel blieb der Display-Block Luft (unsichtbar, nur die Hitbox war da). Unbekannte Schlüssel
	 * werden ignoriert, also stehen hier beide.
	 */
	private static String blockStateNbt(String block) {
		return "{Name:\"minecraft:" + block + "\",id:\"minecraft:" + block + "\"}";
	}

	/** Vektor (x, y, z) mit Quaternion (qx, qy, qz, qw) drehen */
	private static double[] rotate(double qx, double qy, double qz, double qw, double x, double y, double z) {
		double tx = 2 * (qy * z - qz * y);
		double ty = 2 * (qz * x - qx * z);
		double tz = 2 * (qx * y - qy * x);
		return new double[] {
				x + qw * tx + (qy * tz - qz * ty),
				y + qw * ty + (qz * tx - qx * tz),
				z + qw * tz + (qx * ty - qy * tx)};
	}

	private String snakeColor(MinecraftServer server, ServerPlayer player) {
		List<ServerPlayer> players = new ArrayList<>(server.getPlayerList().getPlayers());
		players.sort((a, b) -> a.getUUID().compareTo(b.getUUID()));
		int index = Math.max(0, players.indexOf(player));
		return SNAKE_COLORS[index % SNAKE_COLORS.length];
	}

	private void expireSnake(MinecraftServer server, boolean all) {
		if (all) {
			clearSnake(server);
			return;
		}
		while (!snakeOrder.isEmpty() && snakeOrder.peek().until() <= tick) {
			SnakePoint point = snakeOrder.poll();
			List<SnakePoint> list = snakeGrid.get(point.cell());
			if (list != null) {
				list.remove(point);
				if (list.isEmpty()) {
					snakeGrid.remove(point.cell());
				}
			}
		}
		if (snakeEntities) {
			// Die Linien-Stücke dieser Sekunde entfernen (@e erfasst alle Welten)
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
					"kill @e[type=minecraft:block_display,tag=csnake_" + (tick / 20) + "]");
		}
	}

	private void clearSnake(MinecraftServer server) {
		snakeGrid.clear();
		snakeOrder.clear();
		snakeStart.clear();
		snakeLast.clear();
		if (server != null && snakeEntities) {
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
					"kill @e[type=minecraft:block_display,tag=csnake]");
			snakeEntities = false;
		}
	}

	// ------------------------------------------------------------------
	// 9. Mob töten = zufälliger permanenter Effekt
	// ------------------------------------------------------------------

	public void onEntityDeath(LivingEntity entity, DamageSource source) {
		if (!s().extraKillEffect || !running() || entity instanceof Player || !(entity instanceof Mob)
				|| MobChallenge.get().disguises().isDisguise(entity) || ArmyBattle.get().isArmyMob(entity)) {
			return;
		}
		Entity killer = source.getEntity();
		if (!(killer instanceof ServerPlayer)) {
			killer = entity.getKillCredit();
		}
		if (!(killer instanceof ServerPlayer player)) {
			return;
		}
		List<Holder<MobEffect>> all = effects();
		List<int[]> gained = gainedEffects.computeIfAbsent(player.getUUID(), k -> new ArrayList<>());
		List<int[]> options = new ArrayList<>();
		for (int i = 0; i < all.size(); i++) {
			int levels = singleLevel(all.get(i)) ? 1 : 3;
			for (int amp = 0; amp < levels; amp++) {
				boolean taken = false;
				for (int[] g : gained) {
					if (g[0] == i && g[1] == amp) {
						taken = true;
						break;
					}
				}
				if (!taken) {
					options.add(new int[] {i, amp});
				}
			}
		}
		if (options.isEmpty()) {
			player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("Du hast schon alle Effekte!").withStyle(ChatFormatting.GOLD)));
			return;
		}
		int[] pick = options.get(random.nextInt(options.size()));
		gained.add(pick);
		Holder<MobEffect> effect = all.get(pick[0]);
		player.addEffect(new MobEffectInstance(effect, -1, pick[1], false, true, true));
		player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("Neuer Effekt: ").withStyle(ChatFormatting.GOLD)
				.append(effect.value().getDisplayName().copy().withStyle(ChatFormatting.AQUA))
				.append(Component.literal(" " + roman(pick[1] + 1)).withStyle(ChatFormatting.AQUA))));
	}

	/** Nach dem Respawn bekommt man seine gesammelten Effekte zurück */
	public void onRespawn(ServerPlayer player) {
		if (!s().extraKillEffect) {
			return;
		}
		List<int[]> gained = gainedEffects.get(player.getUUID());
		if (gained == null) {
			return;
		}
		List<Holder<MobEffect>> all = effects();
		for (int[] g : gained) {
			if (g[0] < all.size()) {
				player.addEffect(new MobEffectInstance(all.get(g[0]), -1, g[1], false, true, true));
			}
		}
	}

	private List<Holder<MobEffect>> effects() {
		if (effects == null) {
			effects = new ArrayList<>();
			for (MobEffect effect : BuiltInRegistries.MOB_EFFECT) {
				String id = BuiltInRegistries.MOB_EFFECT.getKey(effect).getPath();
				if (!id.equals("instant_health") && !id.equals("instant_damage") && !id.equals("saturation")) {
					effects.add(BuiltInRegistries.MOB_EFFECT.wrapAsHolder(effect));
				}
			}
		}
		return effects;
	}

	private static boolean singleLevel(Holder<MobEffect> effect) {
		String id = effect.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
		return switch (id) {
			case "night_vision", "invisibility", "water_breathing", "fire_resistance", "glowing", "slow_falling",
					"blindness", "darkness", "nausea", "dolphins_grace" -> true;
			default -> false;
		};
	}

	private static String roman(int n) {
		return switch (n) {
			case 1 -> "I";
			case 2 -> "II";
			case 3 -> "III";
			default -> String.valueOf(n);
		};
	}

	// ------------------------------------------------------------------
	// 10. Mob schlagen = Platz mit zufälligem Mob tauschen
	// ------------------------------------------------------------------

	public void onDamage(LivingEntity victim, DamageSource source) {
		if (!s().extraHitSwap || !running() || !(victim instanceof Mob) || !(source.getEntity() instanceof ServerPlayer player)
				|| source.getDirectEntity() != player) {
			return;
		}
		Long last = lastSwap.get(player.getUUID());
		if (last != null && tick - last < 10) {
			return;
		}
		MinecraftServer server = player.level().getServer();
		if (server == null) {
			return;
		}
		List<Mob> candidates = new ArrayList<>();
		for (ServerLevel level : server.getAllLevels()) {
			boolean nether = level.dimension().equals(Level.NETHER);
			for (Entity entity : level.getAllEntities()) {
				if (entity instanceof Mob mob && mob != victim && mob.isAlive() && !mob.isRemoved()
						&& !MobChallenge.get().disguises().isDisguise(mob) && !ArmyBattle.get().isArmyMob(mob)
						&& !(nether && mob.getY() >= 127)) {
					candidates.add(mob);
				}
			}
		}
		if (candidates.isEmpty()) {
			return;
		}
		lastSwap.put(player.getUUID(), tick);
		Mob other = candidates.get(random.nextInt(candidates.size()));
		ServerLevel playerLevel = player.level();
		double px = player.getX();
		double py = player.getY();
		double pz = player.getZ();
		ServerLevel mobLevel = (ServerLevel) other.level();
		double mx = other.getX();
		double my = other.getY();
		double mz = other.getZ();
		player.teleportTo(mobLevel, mx, my, mz, Set.of(), player.getYRot(), player.getXRot(), true);
		other.teleportTo(playerLevel, px, py, pz, Set.of(), other.getYRot(), other.getXRot(), true);
		player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal("Getauscht mit: ").withStyle(ChatFormatting.GOLD)
				.append(other.getType().getDescription().copy().withStyle(ChatFormatting.AQUA))));
	}

	// ------------------------------------------------------------------
	// 11. Tick-Uhr
	// ------------------------------------------------------------------

	public InteractionResult onUseItem(Player player, InteractionHand hand) {
		ItemStack stack = player.getItemInHand(hand);
		if (!TickClock.isClock(stack) || !(player instanceof ServerPlayer serverPlayer)) {
			return InteractionResult.PASS;
		}
		if (!s().extraTickClock) {
			return InteractionResult.FAIL;
		}
		MinecraftServer server = serverPlayer.level().getServer();
		if (server != null) {
			setTickRate(server, (tickRateIndex + 1) % TICK_RATES.length);
			ChallengeManager.broadcast(server, Component.literal(player.getName().getString() + " stellt die Zeit auf: ").withStyle(ChatFormatting.GRAY)
					.append(Component.literal(TICK_NAMES[tickRateIndex]).withStyle(ChatFormatting.AQUA)));
		}
		return InteractionResult.SUCCESS;
	}

	private static final Identifier FAST_ID = de.bob.challenges.ChallengesMod.id("tick_fast");

	/** Bei „Ganz schnell“ laufen und arbeiten auch die Spieler 3× so schnell */
	private static void applySpeed(ServerPlayer player, boolean fast) {
		applyModifier(player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED), fast);
		applyModifier(player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.BLOCK_BREAK_SPEED), fast);
		applyModifier(player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED), fast);
	}

	private static void applyModifier(net.minecraft.world.entity.ai.attributes.AttributeInstance attribute, boolean fast) {
		if (attribute == null) {
			return;
		}
		boolean has = attribute.getModifier(FAST_ID) != null;
		if (fast && !has) {
			attribute.addTransientModifier(new net.minecraft.world.entity.ai.attributes.AttributeModifier(FAST_ID, 2.0,
					net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
		} else if (!fast && has) {
			attribute.removeModifier(FAST_ID);
		}
	}

	private void setTickRate(MinecraftServer server, int index) {
		if (server == null) {
			return;
		}
		if (index == tickRateIndex && !tickRateChanged && index == 0) {
			return;
		}
		tickRateIndex = index;
		tickRateChanged = index != 0;
		server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "tick rate " + TICK_RATES[index]);
	}
}
