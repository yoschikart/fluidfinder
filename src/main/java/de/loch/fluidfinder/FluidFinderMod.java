package de.loch.fluidfinder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;

/**
 * Fluid Finder: Client-Cheat, der Wasser und Lava in einem gewaehlten Bereich findet.
 *
 * Tasten (im Menue "Steuerung" aenderbar):
 *   Z = Ecke 1 setzen (deine Blockposition)
 *   X = Ecke 2 setzen
 *   V = Anzeige an/aus
 *   B = Loch-Bereich (x 782..1063, z 1489..1770, ganze Hoehe)
 *   N = Bereich loeschen
 */
public class FluidFinderMod implements ClientModInitializer {
	public static final String MOD_ID = "fluidfinder";

	// Loch-Bereich aus dem Projekt
	private static final int LOCH_MIN_X = 782;
	private static final int LOCH_MAX_X = 1063;
	private static final int LOCH_MIN_Z = 1489;
	private static final int LOCH_MAX_Z = 1770;
	private static final int OVERWORLD_MIN_Y = -64;
	private static final int OVERWORLD_MAX_Y = 319;

	// Wie viele Block-Abfragen pro Tick fuer den Scan erlaubt sind
	private static final int SCAN_BUDGET_PER_TICK = 150_000;
	// Partikel-Umkreis um den Spieler
	private static final int PARTICLE_RADIUS = 20;
	private static final int MAX_PARTICLES_PER_PASS = 60;

	private static final long NONE = Long.MIN_VALUE;

	private KeyMapping keyPos1;
	private KeyMapping keyPos2;
	private KeyMapping keyToggle;
	private KeyMapping keyLoch;
	private KeyMapping keyClear;

	private boolean enabled = true;
	private boolean hasArea = false;
	private BlockPos corner1 = null;
	private BlockPos corner2 = null;
	private int minX, maxX, minY, maxY, minZ, maxZ;

	// Scan-Zustand
	private final Map<Long, ChunkData> results = new HashMap<>();
	private List<Long> queue = new ArrayList<>();
	private int queueIndex = 0;
	private int totalChunksInArea = 0;
	private int loadedChunksInArea = 0;
	private int sweepCount = 0;

	// Angezeigte Werte (werden alle paar Ticks aktualisiert)
	private long waterTotal = 0;
	private long lavaTotal = 0;
	private long nearestWater = NONE;
	private long nearestLava = NONE;
	private int tickCounter = 0;

	private static class ChunkData {
		int water;
		int lava;
		final List<Long> waterSamples = new ArrayList<>();
		final List<Long> lavaSamples = new ArrayList<>();
	}

	@Override
	public void onInitializeClient() {
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
		keyPos1 = register("pos1", InputConstants.KEY_Z, category);
		keyPos2 = register("pos2", InputConstants.KEY_X, category);
		keyToggle = register("toggle", InputConstants.KEY_V, category);
		keyLoch = register("loch", InputConstants.KEY_B, category);
		keyClear = register("clear", InputConstants.KEY_N, category);

		ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
		HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT, Identifier.fromNamespaceAndPath(MOD_ID, "hud"), this::renderHud);
	}

	private static KeyMapping register(String name, int key, KeyMapping.Category category) {
		return KeyMappingHelper.registerKeyMapping(
				new KeyMapping("key." + MOD_ID + "." + name, InputConstants.Type.KEYBOARD, key, category));
	}

	// ------------------------------------------------------------------ Tick

	private void onTick(Minecraft client) {
		LocalPlayer player = client.player;
		ClientLevel level = client.level;
		if (player == null || level == null) {
			return;
		}

		while (keyPos1.consumeClick()) {
			corner1 = player.blockPosition();
			msg(player, "Ecke 1: " + fmt(corner1));
			updateArea(player);
		}
		while (keyPos2.consumeClick()) {
			corner2 = player.blockPosition();
			msg(player, "Ecke 2: " + fmt(corner2));
			updateArea(player);
		}
		while (keyToggle.consumeClick()) {
			enabled = !enabled;
			msg(player, "Fluid Finder " + (enabled ? "AN" : "AUS"));
		}
		while (keyLoch.consumeClick()) {
			setArea(LOCH_MIN_X, OVERWORLD_MIN_Y, LOCH_MIN_Z, LOCH_MAX_X, OVERWORLD_MAX_Y, LOCH_MAX_Z);
			msg(player, "Loch-Bereich gesetzt (ganze Hoehe)");
		}
		while (keyClear.consumeClick()) {
			hasArea = false;
			corner1 = null;
			corner2 = null;
			results.clear();
			queue = new ArrayList<>();
			queueIndex = 0;
			waterTotal = 0;
			lavaTotal = 0;
			nearestWater = NONE;
			nearestLava = NONE;
			msg(player, "Bereich geloescht");
		}

		if (!enabled || !hasArea) {
			return;
		}

		scan(level, player);

		tickCounter++;
		if (tickCounter % 10 == 0) {
			recomputeSummary(player);
		}
		if (tickCounter % 4 == 0) {
			spawnParticles(level, player);
		}
	}

	private void updateArea(LocalPlayer player) {
		if (corner1 == null || corner2 == null) {
			return;
		}
		setArea(
				Math.min(corner1.getX(), corner2.getX()), Math.min(corner1.getY(), corner2.getY()), Math.min(corner1.getZ(), corner2.getZ()),
				Math.max(corner1.getX(), corner2.getX()), Math.max(corner1.getY(), corner2.getY()), Math.max(corner1.getZ(), corner2.getZ()));
		msg(player, "Bereich gesetzt: " + (maxX - minX + 1) + " x " + (maxY - minY + 1) + " x " + (maxZ - minZ + 1));
	}

	private void setArea(int x1, int y1, int z1, int x2, int y2, int z2) {
		minX = x1;
		minY = y1;
		minZ = z1;
		maxX = x2;
		maxY = y2;
		maxZ = z2;
		hasArea = true;
		results.clear();
		queue = new ArrayList<>();
		queueIndex = 0;
		sweepCount = 0;
		waterTotal = 0;
		lavaTotal = 0;
		nearestWater = NONE;
		nearestLava = NONE;
	}

	// ------------------------------------------------------------------ Scan

	private void scan(ClientLevel level, LocalPlayer player) {
		if (queueIndex >= queue.size()) {
			rebuildQueue(player);
		}
		int budget = SCAN_BUDGET_PER_TICK;
		while (budget > 0 && queueIndex < queue.size()) {
			long key = queue.get(queueIndex++);
			int cx = (int) key;
			int cz = (int) (key >> 32);
			budget -= scanChunk(level, cx, cz);
		}
	}

	private void rebuildQueue(LocalPlayer player) {
		sweepCount++;
		int minCX = minX >> 4;
		int maxCX = maxX >> 4;
		int minCZ = minZ >> 4;
		int maxCZ = maxZ >> 4;
		int pcx = player.blockPosition().getX() >> 4;
		int pcz = player.blockPosition().getZ() >> 4;

		List<Long> list = new ArrayList<>();
		for (int cx = minCX; cx <= maxCX; cx++) {
			for (int cz = minCZ; cz <= maxCZ; cz++) {
				list.add(chunkKey(cx, cz));
			}
		}
		// Naechste Chunks zuerst
		list.sort((a, b) -> Long.compare(dist2(a, pcx, pcz), dist2(b, pcx, pcz)));
		queue = list;
		queueIndex = 0;
		totalChunksInArea = list.size();
	}

	private static long chunkKey(int cx, int cz) {
		return ((long) cz << 32) | (cx & 0xffffffffL);
	}

	private static long dist2(long key, int pcx, int pcz) {
		long dx = (int) key - pcx;
		long dz = (int) (key >> 32) - pcz;
		return dx * dx + dz * dz;
	}

	/** Scannt einen Chunk und gibt die ungefaehren Kosten (Block-Abfragen) zurueck. */
	private int scanChunk(ClientLevel level, int cx, int cz) {
		long key = chunkKey(cx, cz);
		LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
		if (chunk == null) {
			results.remove(key);
			return 1;
		}

		LevelChunkSection[] sections = chunk.getSections();
		ChunkData data = new ChunkData();
		int cost = 16;
		int baseX = cx << 4;
		int baseZ = cz << 4;

		for (int by = minY & ~15; by <= maxY; by += 16) {
			int idx = chunk.getSectionIndex(by);
			if (idx < 0 || idx >= sections.length) {
				continue;
			}
			LevelChunkSection section = sections[idx];
			if (section.hasOnlyAir()) {
				cost += 1;
				continue;
			}
			if (!section.maybeHas(state -> !state.getFluidState().isEmpty())) {
				cost += 4;
				continue;
			}
			cost += 4096;
			long wSample = NONE;
			long lSample = NONE;
			for (int ly = 0; ly < 16; ly++) {
				int y = by + ly;
				if (y < minY || y > maxY) {
					continue;
				}
				for (int lz = 0; lz < 16; lz++) {
					int z = baseZ + lz;
					if (z < minZ || z > maxZ) {
						continue;
					}
					for (int lx = 0; lx < 16; lx++) {
						int x = baseX + lx;
						if (x < minX || x > maxX) {
							continue;
						}
						FluidState fluid = section.getBlockState(lx, ly, lz).getFluidState();
						if (fluid.isEmpty()) {
							continue;
						}
						if (fluid.is(FluidTags.WATER)) {
							data.water++;
							if (wSample == NONE) {
								wSample = BlockPos.asLong(x, y, z);
							}
						} else if (fluid.is(FluidTags.LAVA)) {
							data.lava++;
							if (lSample == NONE) {
								lSample = BlockPos.asLong(x, y, z);
							}
						}
					}
				}
			}
			if (wSample != NONE) {
				data.waterSamples.add(wSample);
			}
			if (lSample != NONE) {
				data.lavaSamples.add(lSample);
			}
		}

		results.put(key, data);
		return cost;
	}

	private void recomputeSummary(LocalPlayer player) {
		long w = 0;
		long l = 0;
		int loaded = 0;
		double px = player.getX();
		double py = player.getY();
		double pz = player.getZ();
		double bestW = Double.MAX_VALUE;
		double bestL = Double.MAX_VALUE;
		long nearW = NONE;
		long nearL = NONE;

		for (ChunkData d : results.values()) {
			loaded++;
			w += d.water;
			l += d.lava;
			for (long s : d.waterSamples) {
				double dd = dist2(s, px, py, pz);
				if (dd < bestW) {
					bestW = dd;
					nearW = s;
				}
			}
			for (long s : d.lavaSamples) {
				double dd = dist2(s, px, py, pz);
				if (dd < bestL) {
					bestL = dd;
					nearL = s;
				}
			}
		}
		waterTotal = w;
		lavaTotal = l;
		loadedChunksInArea = loaded;
		nearestWater = nearW;
		nearestLava = nearL;
	}

	private static double dist2(long pos, double px, double py, double pz) {
		double dx = BlockPos.getX(pos) + 0.5 - px;
		double dy = BlockPos.getY(pos) + 0.5 - py;
		double dz = BlockPos.getZ(pos) + 0.5 - pz;
		return dx * dx + dy * dy + dz * dz;
	}

	// ------------------------------------------------------------- Partikel

	private void spawnParticles(ClientLevel level, LocalPlayer player) {
		BlockPos p = player.blockPosition();
		int x0 = Math.max(minX, p.getX() - PARTICLE_RADIUS);
		int x1 = Math.min(maxX, p.getX() + PARTICLE_RADIUS);
		int y0 = Math.max(minY, p.getY() - PARTICLE_RADIUS);
		int y1 = Math.min(maxY, p.getY() + PARTICLE_RADIUS);
		int z0 = Math.max(minZ, p.getZ() - PARTICLE_RADIUS);
		int z1 = Math.min(maxZ, p.getZ() + PARTICLE_RADIUS);

		ThreadLocalRandom rnd = ThreadLocalRandom.current();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int spawned = 0;
		for (int x = x0; x <= x1 && spawned < MAX_PARTICLES_PER_PASS; x++) {
			for (int y = y0; y <= y1 && spawned < MAX_PARTICLES_PER_PASS; y++) {
				for (int z = z0; z <= z1 && spawned < MAX_PARTICLES_PER_PASS; z++) {
					pos.set(x, y, z);
					FluidState fluid = level.getBlockState(pos).getFluidState();
					if (fluid.isEmpty()) {
						continue;
					}
					// Zufaellig ausduennen, damit nicht nur die ersten Bloecke Partikel bekommen
					if (rnd.nextInt(12) != 0) {
						continue;
					}
					if (fluid.is(FluidTags.WATER)) {
						level.addParticle(ParticleTypes.SOUL_FIRE_FLAME, x + 0.5, y + 0.5, z + 0.5, 0.0, 0.0, 0.0);
						spawned++;
					} else if (fluid.is(FluidTags.LAVA)) {
						level.addParticle(ParticleTypes.FLAME, x + 0.5, y + 0.5, z + 0.5, 0.0, 0.0, 0.0);
						spawned++;
					}
				}
			}
		}
	}

	// ------------------------------------------------------------------- HUD

	private void renderHud(GuiGraphicsExtractor graphics, DeltaTracker tickCounterTracker) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || !enabled || mc.options.hideGui) {
			return;
		}
		var font = mc.font;
		int x = 6;
		int y = 6;
		int white = 0xFFFFFFFF;
		int blue = 0xFF55CCFF;
		int orange = 0xFFFF9933;
		int gray = 0xFFAAAAAA;

		graphics.text(font, "Fluid Finder  [Z/X Ecken, B Loch, N loeschen, V an/aus]", x, y, gray);
		y += 11;

		if (!hasArea) {
			graphics.text(font, "Kein Bereich gesetzt. Z und X druecken oder B fuer das Loch.", x, y, white);
			return;
		}

		graphics.text(font, "Bereich: x " + minX + ".." + maxX + "  y " + minY + ".." + maxY + "  z " + minZ + ".." + maxZ, x, y, gray);
		y += 11;
		graphics.text(font, "Wasser: " + waterTotal, x, y, blue);
		y += 11;
		graphics.text(font, "Lava:   " + lavaTotal, x, y, orange);
		y += 11;

		int pct = queue.isEmpty() ? 0 : (int) (100L * queueIndex / queue.size());
		graphics.text(font, "Chunks geladen: " + loadedChunksInArea + "/" + totalChunksInArea + "  Scan: " + pct + "%  Durchlauf " + sweepCount, x, y, gray);
		y += 11;
		if (totalChunksInArea > 0 && loadedChunksInArea < totalChunksInArea) {
			graphics.text(font, "Achtung: ungeladene Chunks sind nicht mitgezaehlt!", x, y, 0xFFFF5555);
			y += 11;
		}

		y = hudNearest(graphics, player, "Naechstes Wasser", nearestWater, blue, x, y);
		hudNearest(graphics, player, "Naechste Lava", nearestLava, orange, x, y);
	}

	private int hudNearest(GuiGraphicsExtractor graphics, LocalPlayer player, String label, long pos, int color, int x, int y) {
		var font = Minecraft.getInstance().font;
		if (pos == NONE) {
			graphics.text(font, label + ": keins gefunden", x, y, 0xFF55FF55);
			return y + 11;
		}
		int tx = BlockPos.getX(pos);
		int ty = BlockPos.getY(pos);
		int tz = BlockPos.getZ(pos);
		double dx = tx + 0.5 - player.getX();
		double dy = ty + 0.5 - player.getY();
		double dz = tz + 0.5 - player.getZ();
		int dist = (int) Math.sqrt(dx * dx + dy * dy + dz * dz);

		double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
		double rel = targetYaw - player.getYRot();
		rel = ((rel % 360.0) + 540.0) % 360.0 - 180.0;
		int dir = (int) Math.round(rel / 45.0);
		dir = ((dir % 8) + 8) % 8;
		String[] arrows = {"^", "^>", ">", "v>", "v", "<v", "<", "<^"};
		String vertical = dy > 3 ? " (hoeher)" : dy < -3 ? " (tiefer)" : "";

		graphics.text(font, label + ": " + tx + " " + ty + " " + tz + "  " + dist + " m  " + arrows[dir] + vertical, x, y, color);
		return y + 11;
	}

	// ----------------------------------------------------------------- Utils

	private static void msg(LocalPlayer player, String text) {
		player.sendSystemMessage(Component.literal("[FluidFinder] " + text));
	}

	private static String fmt(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}
}
