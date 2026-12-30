package org.mtr.mod.block;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.mod.render.RenderVehicleHelper;

import java.nio.file.Files;
import java.nio.file.Path;

public final class PlatformGateDoorBehaviorTest {

	@Test
	public void normalTwoLeafDoorKeepsDeclaredSide() {
		Assertions.assertFalse(
				PlatformGateDoorLogic.resolveEffectiveSideRight(false, true, false, false),
				"normal left leaf with partner in CW(facing) keeps LEFT"
		);
		Assertions.assertTrue(
				PlatformGateDoorLogic.resolveEffectiveSideRight(true, true, false, false),
				"normal right leaf with partner in CCW(facing) keeps RIGHT"
		);
	}

	@Test
	public void swappedTwoLeafDoorFlipsToEffectiveSideSoBothLeavesSlideOutward() {
		// Reproduces south/west swapped PSD rows (e.g. Tianqiong P2 facing=south):
		// leaf at west block has side=left with glass at CW(south)=west and partner at CCW(south)=east;
		// leaf at east block has side=right with glass at CCW(south)=east and partner at CW(south)=west.
		final boolean westLeafEffectiveRight = PlatformGateDoorLogic.resolveEffectiveSideRight(false, false, true, false);
		final boolean eastLeafEffectiveRight = PlatformGateDoorLogic.resolveEffectiveSideRight(true, false, true, false);

		Assertions.assertTrue(westLeafEffectiveRight, "swapped left leaf on west block must resolve to RIGHT");
		Assertions.assertFalse(eastLeafEffectiveRight, "swapped right leaf on east block must resolve to LEFT");

		// For facing=south, local +X is world +X (east); RenderPSDAPGDoor translates open * (effectiveRight ? -1 : +1).
		// Verify both leaves open AWAY from each other: west leaf moves -1 (into west glass), east leaf moves +1 (into east glass).
		final double westLeafOpenWorldX = 24.0 + (westLeafEffectiveRight ? -1.0 : 1.0);
		final double eastLeafOpenWorldX = 25.0 + (eastLeafEffectiveRight ? -1.0 : 1.0);
		Assertions.assertEquals(23.0, westLeafOpenWorldX, 1E-9, "west leaf must slide into west glass pocket at x=23");
		Assertions.assertEquals(26.0, eastLeafOpenWorldX, 1E-9, "east leaf must slide into east glass pocket at x=26");
	}

	@Test
	public void adjacentNormalPairsDoNotFalseSwap() {
		// In an [L, R, L, R] run, each leaf already has a matching partner in its expected direction.
		Assertions.assertFalse(PlatformGateDoorLogic.resolveEffectiveSideRight(false, true, true, false));
		Assertions.assertTrue(PlatformGateDoorLogic.resolveEffectiveSideRight(true, true, true, false));
	}

	@Test
	public void isolatedLeafAndTripleHorizontalLiftDoorsKeepDeclaredSide() {
		// Single-block odd door or broken orphan leaf (no door on either side)
		Assertions.assertFalse(PlatformGateDoorLogic.resolveEffectiveSideRight(false, false, false, false));
		Assertions.assertTrue(PlatformGateDoorLogic.resolveEffectiveSideRight(true, false, false, false));

		// Three-block TripleHorizontalBlock (BlockLiftDoorOdd) must never be flipped
		Assertions.assertFalse(PlatformGateDoorLogic.resolveEffectiveSideRight(false, false, true, true));
		Assertions.assertTrue(PlatformGateDoorLogic.resolveEffectiveSideRight(true, false, true, true));
	}

	@Test
	public void openPlatformWithoutGatesStillOpensVehicleDoors() {
		Assertions.assertTrue(
				RenderVehicleHelper.shouldOpenVehicleDoorway(true, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY),
				"open platforms (door_type=none, bus stops, open rail platforms) must still open vehicle doors"
		);
		Assertions.assertFalse(
				RenderVehicleHelper.shouldOpenVehicleDoorway(false, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY),
				"no platform and no gates must keep vehicle doors closed"
		);
	}

	@Test
	public void brushLockedGateBlocksVehicleDoorEvenWithPlatformHelperBelow() {
		// Regression test for Req 3b: PlatformHelper sits directly beneath every PSD/APG door,
		// and previously unconditionally set canOpenDoors = true even when the gate was brush-locked.
		Assertions.assertFalse(
				RenderVehicleHelper.shouldOpenVehicleDoorway(true, Double.POSITIVE_INFINITY, 3.51),
				"brush-locked platform gate must prevent the aligned vehicle door from opening despite PlatformHelper underneath"
		);
		Assertions.assertTrue(
				RenderVehicleHelper.shouldOpenVehicleDoorway(true, 3.51, Double.POSITIVE_INFINITY),
				"unlocked platform gate must allow the aligned vehicle door to open"
		);
	}

	@Test
	public void mixedLockedAndUnlockedGatesRespectNearestAlignedGate() {
		// 4-block door pitch with VEHICLE_CHECK_DOOR_RADIUS_XZ = 2:
		// Doorway 1 directly faces locked Gate 1 (distSq=3.51) and grazes unlocked Gate 2 (distSq=14.31)
		Assertions.assertFalse(
				RenderVehicleHelper.shouldOpenVehicleDoorway(true, 14.31, 3.51),
				"doorway aligned with a locked gate must stay closed even if a neighboring unlocked gate grazes the scan box"
		);

		// Doorway 2 directly faces unlocked Gate 2 (distSq=3.51) and grazes locked Gate 1 (distSq=14.31)
		Assertions.assertTrue(
				RenderVehicleHelper.shouldOpenVehicleDoorway(true, 3.51, 14.31),
				"doorway aligned with an unlocked gate must open even if a neighboring locked gate grazes the scan box"
		);

		// Tie / half-locked gate at the same distance must fail safe to closed
		Assertions.assertFalse(
				RenderVehicleHelper.shouldOpenVehicleDoorway(true, 3.67, 3.67),
				"exact distance tie between unlocked and locked gate must fail safe to closed"
		);
		Assertions.assertFalse(
				RenderVehicleHelper.shouldOpenVehicleDoorway(true, 3.67, 3.67 + 5E-5),
				"near-tie within epsilon must fail safe to closed"
		);
	}

	@Test
	public void liftDoorsWithoutPlatformHelperRespectLockState() {
		Assertions.assertTrue(
				RenderVehicleHelper.shouldOpenVehicleDoorway(false, 1.0, Double.POSITIVE_INFINITY),
				"unlocked lift door opens lift cabin door"
		);
		Assertions.assertFalse(
				RenderVehicleHelper.shouldOpenVehicleDoorway(false, Double.POSITIVE_INFINITY, 1.0),
				"brush-locked lift door keeps lift cabin door closed"
		);
	}

	@Test
	public void doorPartConditionsStayClosedWhenAllGatesOnCarriageAreBrushLocked() {
		// 1. Normal closed (moving or stopped with closed doors): doorValue == 0, noOpenDoorways == true
		Assertions.assertTrue(PlatformGateDoorLogic.matchesDoorPartCondition(false, 0.0, true), "DOORS_CLOSED true when closed");
		Assertions.assertFalse(PlatformGateDoorLogic.matchesDoorPartCondition(true, 0.0, true), "DOORS_OPENED false when closed");

		// 2. Normal open (at least one doorway open): doorValue > 0, noOpenDoorways == false
		Assertions.assertFalse(PlatformGateDoorLogic.matchesDoorPartCondition(false, 1.0, false), "DOORS_CLOSED false when a doorway is open");
		Assertions.assertTrue(PlatformGateDoorLogic.matchesDoorPartCondition(true, 1.0, false), "DOORS_OPENED true when a doorway is open");

		// 3. All gates facing carriage brush-locked while server opens consist doors: doorValue > 0, noOpenDoorways == true
		// Must keep DOORS_CLOSED parts visible (closed door models / door_light_off) and DOORS_OPENED hidden!
		Assertions.assertTrue(PlatformGateDoorLogic.matchesDoorPartCondition(false, 1.0, true), "DOORS_CLOSED must remain true when all gates are brush-locked");
		Assertions.assertFalse(PlatformGateDoorLogic.matchesDoorPartCondition(true, 1.0, true), "DOORS_OPENED must remain false when all gates are brush-locked");

		// 4. 2-tick doorCooldown tail right after closing reaches 0: doorValue == 0, noOpenDoorways == false
		// Stays paired with VehicleResource.queue (optimizedModels + optimizedModelDoor) with zero blink.
		Assertions.assertFalse(PlatformGateDoorLogic.matchesDoorPartCondition(false, 0.0, false), "DOORS_CLOSED false during doorCooldown tail");
		Assertions.assertTrue(PlatformGateDoorLogic.matchesDoorPartCondition(true, 0.0, false), "DOORS_OPENED true during doorCooldown tail");
	}

	@Test
	public void sourceWiringGuardsInterlockAndSwappedLeafResolution() throws Exception {
		final String helperSrc = Files.readString(resolveFabricJava("org/mtr/mod/render/RenderVehicleHelper.java"));
		Assertions.assertTrue(helperSrc.contains("BlockPSDAPGDoorBase.isDoorUnlocked("), "canOpenDoors must validate full gate unlock state");
		Assertions.assertTrue(helperSrc.contains("shouldOpenVehicleDoorway(hasPlatform, nearestUnlockedGateDistSq, nearestLockedGateDistSq)"), "canOpenDoors must delegate interlock decision to shouldOpenVehicleDoorway");
		Assertions.assertTrue(helperSrc.contains("if (canOpenDoors && unlockedDoorEntities != null)"), "setDoorValue must only fire when the doorway actually opens");

		final String vehicleResSrc = Files.readString(resolveFabricJava("org/mtr/mod/resource/VehicleResource.java"));
		Assertions.assertTrue(vehicleResSrc.contains("PlatformGateDoorLogic.matchesDoorPartCondition(false,"), "DOORS_CLOSED must delegate to PlatformGateDoorLogic.matchesDoorPartCondition");
		Assertions.assertTrue(vehicleResSrc.contains("PlatformGateDoorLogic.matchesDoorPartCondition(true,"), "DOORS_OPENED must delegate to PlatformGateDoorLogic.matchesDoorPartCondition");

		final String renderDoorSrc = Files.readString(resolveFabricJava("org/mtr/mod/render/RenderPSDAPGDoor.java"));
		Assertions.assertTrue(renderDoorSrc.contains("BlockPSDAPGDoorBase.resolveEffectiveSide("), "RenderPSDAPGDoor must resolve swapped door leaves");

		final String doorBaseSrc = Files.readString(resolveFabricJava("org/mtr/mod/block/BlockPSDAPGDoorBase.java"));
		Assertions.assertTrue(doorBaseSrc.contains("PlatformGateDoorLogic.resolveEffectiveSideRight("), "BlockPSDAPGDoorBase must delegate side resolution to PlatformGateDoorLogic");
		Assertions.assertTrue(doorBaseSrc.contains("resolvePartnerDirection("), "BlockPSDAPGDoorBase must use resolved partner direction for door sync, redstone, and brush locking");
	}

	private static Path resolveFabricJava(String relativePath) {
		Path path = Path.of("src", "main", "java", relativePath);
		if (!Files.exists(path)) {
			path = Path.of("fabric").resolve(path);
		}
		Assertions.assertTrue(Files.exists(path), "Expected source file: " + path);
		return path;
	}
}
