package org.mtr.mod.render;

import org.mtr.core.tool.Utilities;
import org.mtr.libraries.it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.mtr.mapping.holder.*;
import org.mtr.mapping.mapper.GraphicsHolder;
import org.mtr.mod.Init;
import org.mtr.mod.Items;
import org.mtr.mod.block.BlockPSDAPGDoorBase;
import org.mtr.mod.block.PlatformGateDoorLogic;
import org.mtr.mod.block.PlatformHelper;

public class RenderVehicleHelper {

	public static final float HALF_PLAYER_WIDTH = 0.3F;
	public static final int VEHICLE_CHECK_DOOR_RADIUS_XZ = 2;
	private static final int CHECK_DOOR_RADIUS_XZ = 1;
	private static final int CHECK_DOOR_RADIUS_Y = 2;
	private static final double RIDE_STEP_THRESHOLD = 0.75;
	private static final double WEATHER_COVER_MIN_Y_OFFSET = 0.5;
	private static final double WEATHER_COVER_HEAD_Y_OFFSET = 1.5;

	/**
	 * Resolves whether a vehicle doorway may open given nearby platform blocks and unlocked/locked platform gates.
	 * A brush-locked ({@code unlocked=false}) gate aligned with (or at least as close as) any unlocked gate blocks
	 * the vehicle doorway even when {@link PlatformHelper} blocks sit directly beneath it.
	 */
	public static boolean shouldOpenVehicleDoorway(boolean hasPlatform, double nearestUnlockedGateDistSq, double nearestLockedGateDistSq) {
		return PlatformGateDoorLogic.shouldOpenVehicleDoorway(hasPlatform, nearestUnlockedGateDistSq, nearestLockedGateDistSq);
	}

	/**
	 * @return whether the doorway is close to platform blocks, unlocked platform screen doors, or unlocked automatic platform gates
	 */
	public static boolean canOpenDoors(Box doorway, PositionAndRotation positionAndRotation, double doorValue) {
		return canOpenDoors(doorway, positionAndRotation, doorValue, CHECK_DOOR_RADIUS_XZ);
	}

	/**
	 * @return whether the doorway is within {@code checkDoorRadiusXZ} blocks of platform blocks, unlocked platform screen doors, or unlocked automatic platform gates
	 */
	public static boolean canOpenDoors(Box doorway, PositionAndRotation positionAndRotation, double doorValue, int checkDoorRadiusXZ) {
		final ClientWorld clientWorld = MinecraftClient.getInstance().getWorldMapped();
		if (clientWorld == null) {
			return false;
		}

		final Vector3d doorwayPosition1 = positionAndRotation.transformForwards(new Vector3d(doorway.getMinXMapped(), doorway.getMaxYMapped(), doorway.getMinZMapped()), Vector3d::rotateX, Vector3d::rotateY, Vector3d::add);
		final Vector3d doorwayPosition2 = positionAndRotation.transformForwards(new Vector3d(doorway.getMaxXMapped(), doorway.getMaxYMapped(), doorway.getMinZMapped()), Vector3d::rotateX, Vector3d::rotateY, Vector3d::add);
		final Vector3d doorwayPosition3 = positionAndRotation.transformForwards(new Vector3d(doorway.getMaxXMapped(), doorway.getMaxYMapped(), doorway.getMaxZMapped()), Vector3d::rotateX, Vector3d::rotateY, Vector3d::add);
		final Vector3d doorwayPosition4 = positionAndRotation.transformForwards(new Vector3d(doorway.getMinXMapped(), doorway.getMaxYMapped(), doorway.getMaxZMapped()), Vector3d::rotateX, Vector3d::rotateY, Vector3d::add);
		final double minX = Math.min(Math.min(doorwayPosition1.getXMapped(), doorwayPosition2.getXMapped()), Math.min(doorwayPosition3.getXMapped(), doorwayPosition4.getXMapped()));
		final double maxX = Math.max(Math.max(doorwayPosition1.getXMapped(), doorwayPosition2.getXMapped()), Math.max(doorwayPosition3.getXMapped(), doorwayPosition4.getXMapped()));
		final double minY = Math.min(Math.min(doorwayPosition1.getYMapped(), doorwayPosition2.getYMapped()), Math.min(doorwayPosition3.getYMapped(), doorwayPosition4.getYMapped()));
		final double maxY = Math.max(Math.max(doorwayPosition1.getYMapped(), doorwayPosition2.getYMapped()), Math.max(doorwayPosition3.getYMapped(), doorwayPosition4.getYMapped()));
		final double minZ = Math.min(Math.min(doorwayPosition1.getZMapped(), doorwayPosition2.getZMapped()), Math.min(doorwayPosition3.getZMapped(), doorwayPosition4.getZMapped()));
		final double maxZ = Math.max(Math.max(doorwayPosition1.getZMapped(), doorwayPosition2.getZMapped()), Math.max(doorwayPosition3.getZMapped(), doorwayPosition4.getZMapped()));
		final int startX = (int) Math.floor(minX - checkDoorRadiusXZ);
		final int endX = (int) Math.floor(maxX + checkDoorRadiusXZ);
		final int startY = (int) Math.floor(minY - CHECK_DOOR_RADIUS_Y);
		final int endY = (int) Math.floor(maxY + CHECK_DOOR_RADIUS_Y);
		final int startZ = (int) Math.floor(minZ - checkDoorRadiusXZ);
		final int endZ = (int) Math.floor(maxZ + checkDoorRadiusXZ);
		final double doorwayCenterX = (minX + maxX) * 0.5;
		final double doorwayCenterZ = (minZ + maxZ) * 0.5;
		boolean hasPlatform = false;
		double nearestUnlockedGateDistSq = Double.POSITIVE_INFINITY;
		double nearestLockedGateDistSq = Double.POSITIVE_INFINITY;
		ObjectArrayList<BlockPSDAPGDoorBase.BlockEntityBase> unlockedDoorEntities = null;

		for (int checkX = startX; checkX <= endX; checkX++) {
			for (int checkY = startY; checkY <= endY; checkY++) {
				for (int checkZ = startZ; checkZ <= endZ; checkZ++) {
					final BlockPos checkPos = Init.newBlockPos(checkX, checkY, checkZ);
					final BlockState blockState = clientWorld.getBlockState(checkPos);
					final Block block = blockState.getBlock();
					if (block.data instanceof PlatformHelper) {
						hasPlatform = true;
					} else if (block.data instanceof BlockPSDAPGDoorBase) {
						final double dx = (checkX + 0.5) - doorwayCenterX;
						final double dz = (checkZ + 0.5) - doorwayCenterZ;
						final double distSq = dx * dx + dz * dz;
						if (BlockPSDAPGDoorBase.isDoorUnlocked(blockState, checkPos, clientWorld::getBlockState)) {
							if (distSq < nearestUnlockedGateDistSq) {
								nearestUnlockedGateDistSq = distSq;
							}
							final BlockEntity blockEntity = clientWorld.getBlockEntity(checkPos);
							if (blockEntity != null && blockEntity.data instanceof BlockPSDAPGDoorBase.BlockEntityBase) {
								if (unlockedDoorEntities == null) {
									unlockedDoorEntities = new ObjectArrayList<>(4);
								}
								unlockedDoorEntities.add((BlockPSDAPGDoorBase.BlockEntityBase) blockEntity.data);
							}
						} else if (distSq < nearestLockedGateDistSq) {
							nearestLockedGateDistSq = distSq;
						}
					}
				}
			}
		}

		final boolean canOpenDoors = shouldOpenVehicleDoorway(hasPlatform, nearestUnlockedGateDistSq, nearestLockedGateDistSq);
		if (canOpenDoors && unlockedDoorEntities != null) {
			for (int i = 0, n = unlockedDoorEntities.size(); i < n; i++) {
				unlockedDoorEntities.get(i).setDoorValue(doorValue);
			}
		}
		return canOpenDoors;
	}

	public static void renderFloorOrDoorway(Box floorOrDoorway, int color, Vector3d playerPosition, PositionAndRotation positionAndRotation, boolean useOffset) {
		final ClientPlayerEntity clientPlayerEntity = MinecraftClient.getInstance().getPlayerMapped();
		if (clientPlayerEntity != null && clientPlayerEntity.isHolding(Items.BRUSH.get())) {
			final int newColor = boxContains(floorOrDoorway,
					playerPosition.getXMapped() - HALF_PLAYER_WIDTH,
					playerPosition.getYMapped(),
					playerPosition.getZMapped() - HALF_PLAYER_WIDTH
			) || boxContains(floorOrDoorway,
					playerPosition.getXMapped() + HALF_PLAYER_WIDTH,
					playerPosition.getYMapped(),
					playerPosition.getZMapped() - HALF_PLAYER_WIDTH
			) || boxContains(floorOrDoorway,
					playerPosition.getXMapped() + HALF_PLAYER_WIDTH,
					playerPosition.getYMapped(),
					playerPosition.getZMapped() + HALF_PLAYER_WIDTH
			) || boxContains(floorOrDoorway,
					playerPosition.getXMapped() - HALF_PLAYER_WIDTH,
					playerPosition.getYMapped(),
					playerPosition.getZMapped() + HALF_PLAYER_WIDTH
			) ? 0xFF00FF00 : color;
			renderBoxPlane(floorOrDoorway, floorOrDoorway.getMaxYMapped(), newColor, positionAndRotation, useOffset);
		}
	}

	public static void renderWeatherCover(Box weatherCoverBox, Vector3d playerPosition, PositionAndRotation positionAndRotation, boolean useOffset) {
		final ClientPlayerEntity clientPlayerEntity = MinecraftClient.getInstance().getPlayerMapped();
		if (clientPlayerEntity != null && clientPlayerEntity.isHolding(Items.BRUSH.get())) {
			final int color = isBelowWeatherCover(weatherCoverBox, playerPosition.getXMapped(), playerPosition.getYMapped(), playerPosition.getZMapped()) ? 0xFF00FF00 : 0xFF00FFFF;
			renderBoxPlane(weatherCoverBox, weatherCoverBox.getMinYMapped(), color, positionAndRotation, useOffset);
		}
	}

	public static boolean boxContains(Box box, double x, double y, double z) {
		return Utilities.isBetween(
				x,
				box.getMinXMapped(),
				box.getMaxXMapped()
		) && Utilities.isBetween(
				y,
				box.getMinYMapped(),
				box.getMaxYMapped(),
				RIDE_STEP_THRESHOLD
		) && Utilities.isBetween(
				z,
				box.getMinZMapped(),
				box.getMaxZMapped()
		);
	}

	public static boolean isBelowWeatherCover(Box weatherCoverBox, double playerX, double playerY, double playerZ) {
		return playerX + HALF_PLAYER_WIDTH >= weatherCoverBox.getMinXMapped()
				&& playerX - HALF_PLAYER_WIDTH <= weatherCoverBox.getMaxXMapped()
				&& playerZ + HALF_PLAYER_WIDTH >= weatherCoverBox.getMinZMapped()
				&& playerZ - HALF_PLAYER_WIDTH <= weatherCoverBox.getMaxZMapped()
				&& weatherCoverBox.getMinYMapped() >= playerY + WEATHER_COVER_MIN_Y_OFFSET
				&& weatherCoverBox.getMaxYMapped() >= playerY + WEATHER_COVER_HEAD_Y_OFFSET;
	}

	private static void renderBoxPlane(Box box, double y, int color, PositionAndRotation positionAndRotation, boolean useOffset) {
		final Vector3d corner1 = positionAndRotation.transformForwards(new Vector3d(box.getMinXMapped(), y, box.getMinZMapped()), Vector3d::rotateX, Vector3d::rotateY, Vector3d::add);
		final Vector3d corner2 = positionAndRotation.transformForwards(new Vector3d(box.getMaxXMapped(), y, box.getMinZMapped()), Vector3d::rotateX, Vector3d::rotateY, Vector3d::add);
		final Vector3d corner3 = positionAndRotation.transformForwards(new Vector3d(box.getMaxXMapped(), y, box.getMaxZMapped()), Vector3d::rotateX, Vector3d::rotateY, Vector3d::add);
		final Vector3d corner4 = positionAndRotation.transformForwards(new Vector3d(box.getMinXMapped(), y, box.getMaxZMapped()), Vector3d::rotateX, Vector3d::rotateY, Vector3d::add);
		final Vector3d zeroVector = Vector3d.getZeroMapped();
		MainRenderer.scheduleRender(QueuedRenderLayer.LINES, (graphicsHolder, offset) -> {
			drawLine(graphicsHolder, corner1, corner2, useOffset ? offset : zeroVector, color);
			drawLine(graphicsHolder, corner2, corner3, useOffset ? offset : zeroVector, color);
			drawLine(graphicsHolder, corner3, corner4, useOffset ? offset : zeroVector, color);
			drawLine(graphicsHolder, corner4, corner1, useOffset ? offset : zeroVector, color);
		});
	}

	private static void drawLine(GraphicsHolder graphicsHolder, Vector3d corner1, Vector3d corner2, Vector3d offset, int color) {
		graphicsHolder.drawLineInWorld(
				(float) (corner1.getXMapped() - offset.getXMapped()), (float) (corner1.getYMapped() - offset.getYMapped()), (float) (corner1.getZMapped() - offset.getZMapped()),
				(float) (corner2.getXMapped() - offset.getXMapped()), (float) (corner2.getYMapped() - offset.getYMapped()), (float) (corner2.getZMapped() - offset.getZMapped()),
				color
		);
	}
}
