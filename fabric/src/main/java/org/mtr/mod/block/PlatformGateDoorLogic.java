package org.mtr.mod.block;

/**
 * Pure, Minecraft-bootstrap-free logic for platform gate / PSD / APG door leaf pairing and
 * vehicle-doorway interlock decisions.
 */
public final class PlatformGateDoorLogic {

	public static final double DOOR_DISTANCE_EPSILON = 1E-4;

	private PlatformGateDoorLogic() {
	}

	/**
	 * Resolves whether a door leaf should act as the {@code RIGHT} leaf.
	 * <p>
	 * Normally {@code LEFT} has its partner in {@code CW(facing)} and {@code RIGHT} has its partner
	 * in {@code CCW(facing)}. When a two-leaf door pair is placed with {@code left}/{@code right}
	 * swapped relative to {@code facing} (no matching partner in the expected direction, while a
	 * matching same-facing opposite-side leaf sits in the opposite direction), flipping the effective
	 * side ensures both leaves slide outward into their glass pockets and synchronize {@code doorValue}.
	 * Three-wide {@link TripleHorizontalBlock} doors and isolated single-block doors are never flipped.
	 */
	public static boolean resolveEffectiveSideRight(
			boolean declaredRight,
			boolean expectedPartnerMatches,
			boolean oppositePartnerMatchesOppositeSide,
			boolean isTripleHorizontal
	) {
		if (isTripleHorizontal) {
			return declaredRight;
		}
		if (!expectedPartnerMatches && oppositePartnerMatchesOppositeSide) {
			return !declaredRight;
		}
		return declaredRight;
	}

	/**
	 * Evaluates whether a vehicle doorway may open given nearby platform blocks and unlocked/locked
	 * platform gates within its horizontal scan radius.
	 * <ul>
	 *   <li>If a brush-locked ({@code unlocked=false}) gate is aligned with (or at least as close as)
	 *       any unlocked gate, the vehicle doorway MUST stay closed even when {@link PlatformHelper}
	 *       blocks sit beneath the locked gate.</li>
	 *   <li>If an unlocked gate is strictly closer to the doorway than a distant locked gate that
	 *       merely grazed the scan box, the doorway opens normally.</li>
	 *   <li>Open platforms with no platform gates ({@link PlatformHelper} only) continue to open normally.</li>
	 * </ul>
	 */
	public static boolean shouldOpenVehicleDoorway(
			boolean hasPlatform,
			double nearestUnlockedGateDistSq,
			double nearestLockedGateDistSq
	) {
		final boolean hasUnlockedGate = Double.isFinite(nearestUnlockedGateDistSq);
		final boolean hasLockedGate = Double.isFinite(nearestLockedGateDistSq);
		if (hasLockedGate) {
			return hasUnlockedGate && nearestUnlockedGateDistSq + DOOR_DISTANCE_EPSILON < nearestLockedGateDistSq;
		}
		return hasUnlockedGate || hasPlatform;
	}

	/**
	 * Evaluates carriage {@code DOORS_CLOSED}/{@code DOORS_OPENED} part conditions from whether any doorway
	 * on the carriage is actually open ({@code !noOpenDoorways}).
	 * <p>
	 * When all platform gates facing a carriage are brush-locked ({@code noOpenDoorways == true}) while the
	 * consist-wide {@code vehicleDoorValue > 0}, {@code DOORS_CLOSED} parts (closed door panels, door-closed
	 * indicators) must remain visible and {@code DOORS_OPENED} parts/indicators must remain hidden, matching
	 * {@code VehicleResource.queue} and {@code ModelPropertiesPart.renderNormal}.
	 */
	public static boolean matchesDoorPartCondition(boolean isDoorsOpenedCondition, double vehicleDoorValue, boolean noOpenDoorways) {
		return isDoorsOpenedCondition ? !noOpenDoorways : noOpenDoorways;
	}
}
