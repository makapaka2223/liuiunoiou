package com.drwal.client;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import com.drwal.DrwalMod;
import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;

/**
 * Czesc kliencka: klawisz F8 (start/stop) + "bot", ktory chodzi do najblizszego drzewa
 * i scina jego podstawe. Reszte (cale drzewo, liscie, sadzenie) robi DrwalMod po stronie serwera.
 */
public class DrwalClient implements ClientModInitializer {
	private static final int SEARCH_RADIUS = 24;
	private static final double REACH = 4.2;

	private KeyMapping toggleKey;
	private BlockPos target;
	private int stuck;
	private int cooldown;
	private int idleCounter;
	private final List<Ign> ignored = new ArrayList<>();

	private record Ign(BlockPos pos, long until, int radius) {}

	@Override
	public void onInitializeClient() {
		toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
				"key.drwal.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8, "category.drwal"));
		ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
	}

	private void toggle(Minecraft mc) {
		if (mc.player == null) return;
		if (!DrwalMod.enabled) {
			if (!mc.hasSingleplayerServer()) {
				mc.player.displayClientMessage(Component.literal(
						"Drwal: dziala tylko w swiecie jednoosobowym / jako host LAN."), true);
				return;
			}
			DrwalMod.enabled = true;
			target = null;
			cooldown = 0;
			mc.player.displayClientMessage(Component.literal("Drwal: START"), true);
		} else {
			DrwalMod.enabled = false;
			target = null;
			releaseKeys(mc);
			mc.player.displayClientMessage(Component.literal("Drwal: STOP"), true);
		}
	}

	private void onTick(Minecraft mc) {
		while (toggleKey.consumeClick()) toggle(mc);
		if (!DrwalMod.enabled) return;

		LocalPlayer p = mc.player;
		ClientLevel lv = mc.level;
		if (p == null || lv == null || mc.gameMode == null) return;
		if (mc.screen != null) { releaseKeys(mc); return; } // pauza w menu/ekwipunku

		long now = lv.getGameTime();
		ignored.removeIf(i -> i.until() < now);

		if (cooldown > 0) {
			cooldown--;
			releaseKeys(mc);
			return;
		}

		if (target == null || !isBase(lv, target)) {
			if (target != null) {
				// podstawa zescieta -> serwer scial reszte i posadzil sadzonki; omijamy to miejsce
				ignored.add(new Ign(target, now + 24000, 7));
				target = null;
				cooldown = 20;
				releaseKeys(mc);
				return;
			}
			target = findTree(p, lv);
			stuck = 0;
			if (target == null) {
				releaseKeys(mc);
				cooldown = 40;
				if (idleCounter++ % 5 == 0) {
					p.displayClientMessage(Component.literal("Drwal: nie widze drzew w poblizu..."), true);
				}
				return;
			}
		}

		Vec3 c = Vec3.atCenterOf(target);
		face(p, c);
		double dist = p.getEyePosition().distanceTo(c);

		if (dist <= REACH) {
			mc.options.keyUp.setDown(false);
			mc.options.keySprint.setDown(false);
			mc.options.keyJump.setDown(false);
			selectAxe(p);
			mc.gameMode.continueDestroyBlock(target, Direction.UP);
			p.swing(InteractionHand.MAIN_HAND);
			if (++stuck > 400) giveUpTarget(now);
		} else {
			mc.options.keyUp.setDown(true);
			mc.options.keySprint.setDown(true);
			mc.options.keyJump.setDown(p.horizontalCollision && p.onGround());
			if (++stuck > 600) giveUpTarget(now);
		}
	}

	private void giveUpTarget(long now) {
		if (target != null) ignored.add(new Ign(target, now + 2400, 0));
		target = null;
		stuck = 0;
	}

	private static boolean isBase(ClientLevel lv, BlockPos b) {
		return lv.getBlockState(b).is(BlockTags.LOGS) && lv.getBlockState(b.below()).is(BlockTags.DIRT);
	}

	private boolean isIgnored(BlockPos b) {
		for (Ign i : ignored) {
			if (Math.abs(i.pos().getX() - b.getX()) <= i.radius() && Math.abs(i.pos().getZ() - b.getZ()) <= i.radius()) {
				return true;
			}
		}
		return false;
	}

	private BlockPos findTree(LocalPlayer p, ClientLevel lv) {
		BlockPos pp = p.blockPosition();
		BlockPos best = null;
		double bestD = Double.MAX_VALUE;
		for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
			for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
				for (int dy = -8; dy <= 12; dy++) {
					BlockPos b = pp.offset(dx, dy, dz);
					if (!isBase(lv, b) || isIgnored(b)) continue;
					double d = b.distSqr(pp);
					if (d < bestD) {
						bestD = d;
						best = b.immutable();
					}
				}
			}
		}
		return best;
	}

	private static void face(LocalPlayer p, Vec3 c) {
		double dx = c.x - p.getX();
		double dy = c.y - p.getEyeY();
		double dz = c.z - p.getZ();
		double h = Math.sqrt(dx * dx + dz * dz);
		p.setYRot((float) Math.toDegrees(Math.atan2(-dx, dz)));
		p.setXRot((float) -Math.toDegrees(Math.atan2(dy, h)));
	}

	private static void selectAxe(LocalPlayer p) {
		for (int i = 0; i < 9; i++) {
			if (p.getInventory().getItem(i).is(ItemTags.AXES)) {
				p.getInventory().selected = i;
				return;
			}
		}
	}

	private static void releaseKeys(Minecraft mc) {
		mc.options.keyUp.setDown(false);
		mc.options.keySprint.setDown(false);
		mc.options.keyJump.setDown(false);
	}
}
