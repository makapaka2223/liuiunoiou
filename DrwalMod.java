package com.drwal;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Logika "po stronie serwera" (w swiecie jednoosobowym / LAN to Twoj wbudowany serwer):
 * gdy wlaczony jest tryb Drwala (F8) i zetniesz PODSTAWE naturalnego drzewa,
 * mod scina cale drzewo (nawet sam czubek), liscie przy nim, wrzuca wszystko do ekwipunku
 * i sadzi sadzonki w miejscach pni (4 dla duzych drzew 2x2).
 */
public class DrwalMod implements ModInitializer {
	/** Przelaczane klawiszem F8 (klient i wbudowany serwer dzialaja w jednym procesie). */
	public static volatile boolean enabled = false;

	private static final int MAX_LOGS = 400;
	private static final Map<Block, Block> SAPLINGS = new HashMap<>();

	static {
		SAPLINGS.put(Blocks.OAK_LOG, Blocks.OAK_SAPLING);
		SAPLINGS.put(Blocks.SPRUCE_LOG, Blocks.SPRUCE_SAPLING);
		SAPLINGS.put(Blocks.BIRCH_LOG, Blocks.BIRCH_SAPLING);
		SAPLINGS.put(Blocks.JUNGLE_LOG, Blocks.JUNGLE_SAPLING);
		SAPLINGS.put(Blocks.ACACIA_LOG, Blocks.ACACIA_SAPLING);
		SAPLINGS.put(Blocks.DARK_OAK_LOG, Blocks.DARK_OAK_SAPLING);
		SAPLINGS.put(Blocks.CHERRY_LOG, Blocks.CHERRY_SAPLING);
		SAPLINGS.put(Blocks.PALE_OAK_LOG, Blocks.PALE_OAK_SAPLING);
	}

	@Override
	public void onInitialize() {
		PlayerBlockBreakEvents.AFTER.register(DrwalMod::onBreak);
	}

	private static void onBreak(Level level, Player player, BlockPos pos, BlockState state, BlockEntity be) {
		if (!enabled) return;
		if (!(level instanceof ServerLevel serverLevel)) return;
		if (!(player instanceof ServerPlayer serverPlayer)) return;
		if (!state.is(BlockTags.LOGS)) return;
		// reagujemy tylko na sciecie podstawy pnia (stoi na ziemi/trawie)
		if (!serverLevel.getBlockState(pos.below()).is(BlockTags.DIRT)) return;
		fell(serverLevel, serverPlayer, pos.immutable(), state.getBlock());
	}

	private static boolean isNaturalLeaf(BlockState st) {
		return st.is(BlockTags.LEAVES)
				&& st.hasProperty(LeavesBlock.PERSISTENT)
				&& !st.getValue(LeavesBlock.PERSISTENT);
	}

	private static void fell(ServerLevel level, ServerPlayer player, BlockPos origin, Block logBlock) {
		// 1) zbierz wszystkie polaczone pnie tego samego typu (z przekatnymi)
		Set<BlockPos> logs = new LinkedHashSet<>();
		Deque<BlockPos> queue = new ArrayDeque<>();
		logs.add(origin);
		queue.add(origin);

		while (!queue.isEmpty() && logs.size() <= MAX_LOGS) {
			BlockPos p = queue.poll();
			for (int dx = -1; dx <= 1; dx++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dz = -1; dz <= 1; dz++) {
						if (dx == 0 && dy == 0 && dz == 0) continue;
						BlockPos n = p.offset(dx, dy, dz);
						if (Math.abs(n.getX() - origin.getX()) > 8 || Math.abs(n.getZ() - origin.getZ()) > 8) continue;
						if (n.getY() < origin.getY() || n.getY() - origin.getY() > 45) continue;
						if (logs.contains(n)) continue;
						if (level.getBlockState(n).is(logBlock)) {
							BlockPos im = n.immutable();
							logs.add(im);
							queue.add(im);
						}
					}
				}
			}
		}
		if (logs.size() > MAX_LOGS) return; // za duze - to pewnie nie jest pojedyncze drzewo

		// 2) ochrona przed scinaniem domkow z kloc: drzewo musi miec naturalne liscie
		boolean natural = false;
		outer:
		for (BlockPos p : logs) {
			for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
				if (isNaturalLeaf(level.getBlockState(p.relative(d)))) {
					natural = true;
					break outer;
				}
			}
		}
		if (!natural) return;

		// 3) miejsca pod sadzonki: najnizsze pnie stojace na ziemi
		List<BlockPos> spots = logs.stream()
				.filter(p -> p.getY() == origin.getY() && level.getBlockState(p.below()).is(BlockTags.DIRT))
				.toList();

		// 4) sciecie pni (origin juz zostal zniszczony przez gracza)
		for (BlockPos p : logs) {
			if (p.equals(origin)) continue;
			BlockState st = level.getBlockState(p);
			if (!st.is(logBlock)) continue;
			giveDrops(level, player, st, p);
			level.destroyBlock(p, false, player);
		}

		// 5) liscie w poblizu pni (z nich leca sadzonki, patyki, jablka)
		Set<BlockPos> leaves = new HashSet<>();
		for (BlockPos p : logs) {
			for (int dx = -2; dx <= 2; dx++) {
				for (int dy = -2; dy <= 2; dy++) {
					for (int dz = -2; dz <= 2; dz++) {
						BlockPos n = p.offset(dx, dy, dz);
						if (leaves.contains(n)) continue;
						if (isNaturalLeaf(level.getBlockState(n))) leaves.add(n.immutable());
					}
				}
			}
		}
		for (BlockPos p : leaves) {
			BlockState st = level.getBlockState(p);
			if (!isNaturalLeaf(st)) continue;
			giveDrops(level, player, st, p);
			level.destroyBlock(p, false, player);
		}

		// 6) sadzenie
		replant(level, player, logBlock, spots);
	}

	private static void giveDrops(ServerLevel level, ServerPlayer player, BlockState st, BlockPos p) {
		List<ItemStack> drops = Block.getDrops(st, level, p, null, player, player.getMainHandItem());
		for (ItemStack s : drops) {
			player.getInventory().add(s);
			if (!s.isEmpty()) player.drop(s, false); // brak miejsca - wyrzuc pod nogi
		}
	}

	private static void replant(ServerLevel level, ServerPlayer player, Block logBlock, List<BlockPos> spots) {
		Block sapling = SAPLINGS.get(logBlock);
		if (sapling == null || spots.isEmpty()) return;

		Inventory inv = player.getInventory();
		int have = 0;
		for (int i = 0; i < inv.getContainerSize(); i++) {
			ItemStack s = inv.getItem(i);
			if (s.is(sapling.asItem())) have += s.getCount();
		}
		if (have < spots.size()) {
			player.displayClientMessage(Component.literal(
					"Drwal: za malo sadzonek (" + have + "/" + spots.size() + ") - nie sadze."), true);
			return;
		}

		BlockState saplingState = sapling.defaultBlockState();
		for (BlockPos spot : spots) {
			if (!level.getBlockState(spot).isAir()) continue;
			if (!saplingState.canSurvive(level, spot)) continue;
			ItemStack found = null;
			for (int i = 0; i < inv.getContainerSize(); i++) {
				ItemStack s = inv.getItem(i);
				if (s.is(sapling.asItem()) && !s.isEmpty()) {
					found = s;
					break;
				}
			}
			if (found == null) break;
			level.setBlock(spot, saplingState, 3);
			found.shrink(1);
		}
	}
}
