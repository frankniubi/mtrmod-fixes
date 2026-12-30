package org.mtr.mod.block;

import org.mtr.core.data.Vehicle;
import org.mtr.core.tool.Utilities;
import org.mtr.mapping.holder.*;
import org.mtr.mapping.mapper.BlockEntityExtension;
import org.mtr.mapping.mapper.BlockWithEntity;
import org.mtr.mapping.tool.HolderBase;
import org.mtr.mod.data.IGui;
import org.mtr.mod.generated.lang.TranslationProvider;
import org.mtr.mod.render.RenderVehicleHelper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Function;

public abstract class BlockPSDAPGDoorBase extends BlockPSDAPGBase implements BlockWithEntity {

	public static final BooleanProperty END = BooleanProperty.of("end");
	public static final BooleanProperty UNLOCKED = BooleanProperty.of("unlocked");

	public static EnumSide resolveEffectiveSide(
			EnumSide declaredSide,
			boolean expectedPartnerMatches,
			boolean oppositePartnerMatchesOppositeSide,
			boolean isTripleHorizontal
	) {
		final boolean effectiveRight = PlatformGateDoorLogic.resolveEffectiveSideRight(
				declaredSide == EnumSide.RIGHT,
				expectedPartnerMatches,
				oppositePartnerMatchesOppositeSide,
				isTripleHorizontal
		);
		return effectiveRight ? EnumSide.RIGHT : EnumSide.LEFT;
	}

	public static boolean isMatchingDoorLeaf(BlockState selfState, BlockState candidateState, boolean requireOppositeSide) {
		if (!(selfState.getBlock().data instanceof BlockPSDAPGDoorBase) || !selfState.isOf(candidateState.getBlock())) {
			return false;
		}
		if (selfState.getBlock().data instanceof TripleHorizontalBlock || candidateState.getBlock().data instanceof TripleHorizontalBlock) {
			return false;
		}
		if (IBlock.getStatePropertySafe(selfState, FACING) != IBlock.getStatePropertySafe(candidateState, FACING)) {
			return false;
		}
		if (IBlock.getStatePropertySafe(selfState, HALF) != IBlock.getStatePropertySafe(candidateState, HALF)) {
			return false;
		}
		return !requireOppositeSide || IBlock.getStatePropertySafe(selfState, SIDE) != IBlock.getStatePropertySafe(candidateState, SIDE);
	}

	public static EnumSide resolveEffectiveSide(BlockPos pos, BlockState state, @Nullable Function<BlockPos, BlockState> stateLookup) {
		final EnumSide declaredSide = IBlock.getStatePropertySafe(state, SIDE);
		if (stateLookup == null || !(state.getBlock().data instanceof BlockPSDAPGDoorBase)) {
			return declaredSide;
		}
		final boolean isTriple = state.getBlock().data instanceof TripleHorizontalBlock;
		if (isTriple) {
			return declaredSide;
		}
		final Direction facing = IBlock.getStatePropertySafe(state, FACING);
		final Direction expectedPartnerDir = declaredSide == EnumSide.RIGHT ? facing.rotateYCounterclockwise() : facing.rotateYClockwise();
		final boolean expectedMatches = isMatchingDoorLeaf(state, stateLookup.apply(pos.offset(expectedPartnerDir)), false);
		final boolean oppositeMatches = !expectedMatches && isMatchingDoorLeaf(state, stateLookup.apply(pos.offset(expectedPartnerDir.getOpposite())), true);
		return resolveEffectiveSide(declaredSide, expectedMatches, oppositeMatches, false);
	}

	public static Direction resolvePartnerDirection(BlockPos pos, BlockState state, @Nullable Function<BlockPos, BlockState> stateLookup) {
		final Direction facing = IBlock.getStatePropertySafe(state, FACING);
		final EnumSide effectiveSide = resolveEffectiveSide(pos, state, stateLookup);
		return effectiveSide == EnumSide.RIGHT ? facing.rotateYCounterclockwise() : facing.rotateYClockwise();
	}

	public static boolean isDoorUnlocked(BlockState state, BlockPos pos, @Nullable Function<BlockPos, BlockState> stateLookup) {
		if (!(state.getBlock().data instanceof BlockPSDAPGDoorBase)) {
			return false;
		}
		if (!IBlock.getStatePropertySafe(state, UNLOCKED)) {
			return false;
		}
		if (stateLookup == null) {
			return true;
		}
		final DoubleBlockHalf half = IBlock.getStatePropertySafe(state, HALF);
		final BlockState verticalTwin = stateLookup.apply(half == DoubleBlockHalf.UPPER ? pos.down() : pos.up());
		if (state.isOf(verticalTwin.getBlock()) && !IBlock.getStatePropertySafe(verticalTwin, UNLOCKED)) {
			return false;
		}
		final Direction facing = IBlock.getStatePropertySafe(state, FACING);
		if (state.getBlock().data instanceof TripleHorizontalBlock) {
			final boolean isCenter = IBlock.getStatePropertySafe(state, TripleHorizontalBlock.CENTER);
			final EnumSide declaredSide = IBlock.getStatePropertySafe(state, SIDE);
			final Direction cw = facing.rotateYClockwise();
			final Direction ccw = facing.rotateYCounterclockwise();
			if (isCenter) {
				return isSameDoorUnlockedOrAbsent(state, stateLookup.apply(pos.offset(cw)))
						&& isSameDoorUnlockedOrAbsent(state, stateLookup.apply(pos.offset(ccw)));
			}
			final Direction inward = declaredSide == EnumSide.LEFT ? cw : ccw;
			return isSameDoorUnlockedOrAbsent(state, stateLookup.apply(pos.offset(inward)))
					&& isSameDoorUnlockedOrAbsent(state, stateLookup.apply(pos.offset(inward, 2)));
		}
		final Direction partnerDir = resolvePartnerDirection(pos, state, stateLookup);
		final BlockState partnerState = stateLookup.apply(pos.offset(partnerDir));
		return !isMatchingDoorLeaf(state, partnerState, false) || IBlock.getStatePropertySafe(partnerState, UNLOCKED);
	}

	private static boolean isSameDoorUnlockedOrAbsent(BlockState selfState, BlockState candidateState) {
		if (!selfState.isOf(candidateState.getBlock())) {
			return true;
		}
		if (IBlock.getStatePropertySafe(selfState, FACING) != IBlock.getStatePropertySafe(candidateState, FACING)
				|| IBlock.getStatePropertySafe(selfState, HALF) != IBlock.getStatePropertySafe(candidateState, HALF)) {
			return true;
		}
		return IBlock.getStatePropertySafe(candidateState, UNLOCKED);
	}

	@Nonnull
	@Override
	public BlockState getStateForNeighborUpdate2(BlockState state, Direction direction, BlockState neighborState, WorldAccess world, BlockPos pos, BlockPos neighborPos) {
		final Direction expectedSideDir = IBlock.getSideDirection(state);
		if (expectedSideDir == direction && !neighborState.isOf(new Block(this))
				&& !isMatchingDoorLeaf(state, world.getBlockState(pos.offset(expectedSideDir.getOpposite())), true)) {
			return Blocks.getAirMapped().getDefaultState();
		} else {
			final BlockState superState = super.getStateForNeighborUpdate2(state, direction, neighborState, world, pos, neighborPos);
			if (superState.getBlock().equals(Blocks.getAirMapped())) {
				return superState;
			} else {
				final Direction partnerDir = resolvePartnerDirection(pos, state, world::getBlockState);
				final boolean end = world.getBlockState(pos.offset(partnerDir.getOpposite())).getBlock().data instanceof BlockPSDAPGGlassEndBase;
				return superState.with(new Property<>(END.data), end);
			}
		}
	}

	@Override
	public void onBreak2(World world, BlockPos pos, BlockState state, PlayerEntity player) {
		BlockPos offsetPos = pos;
		if (IBlock.getStatePropertySafe(state, HALF) == DoubleBlockHalf.UPPER) {
			offsetPos = offsetPos.down();
		}
		final BlockState lowerState = world.getBlockState(offsetPos);
		if (resolveEffectiveSide(offsetPos, lowerState, world::getBlockState) == EnumSide.RIGHT) {
			offsetPos = offsetPos.offset(resolvePartnerDirection(offsetPos, lowerState, world::getBlockState));
		}
		IBlock.onBreakCreative(world, player, offsetPos);
		super.onBreak2(world, pos, state, player);
	}

	@Nonnull
	@Override
	public ActionResult onUse2(BlockState state, World world, BlockPos pos, PlayerEntity player, Hand hand, BlockHitResult hit) {
		return IBlock.checkHoldingBrush(world, player, () -> {
			final boolean unlocked = IBlock.getStatePropertySafe(state, UNLOCKED);
			for (int y = -1; y <= 1; y++) {
				final BlockState scanState = world.getBlockState(pos.up(y));
				if (state.isOf(scanState.getBlock())) {
					lockDoor(world, pos.up(y), scanState, !unlocked);
				}
			}
			player.sendMessage((unlocked ? TranslationProvider.GUI_MTR_PSD_APG_DOOR_LOCKED : TranslationProvider.GUI_MTR_PSD_APG_DOOR_UNLOCKED).getText(), true);
		});
	}

	@Nonnull
	@Override
	public VoxelShape getCollisionShape2(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
		// The serverside collision shape is always empty, and the clientside collision shape is determined by the vehicle door positions the client sees
		final BlockEntity entity = world.getBlockEntity(pos);
		if (entity != null && entity.data instanceof BlockEntityBase && entity.getWorld() != null && entity.getWorld().isClient() && ((BlockEntityBase) entity.data).getDoorValue() == 0) {
			return super.getCollisionShape2(state, world, pos, context);
		} else {
			return VoxelShapes.empty();
		}
	}

	@Override
	public void onEntityCollision2(BlockState state, World world, BlockPos pos, Entity entity) {
		if (world.isClient() && PlayerEntity.isInstance(entity)) {
			final Direction facing = IBlock.getStatePropertySafe(state, FACING);
			final boolean inDoorHitbox;

			// TODO don't hard code these bounds
			switch (facing) {
				case NORTH:
					inDoorHitbox = entity.getZ() + RenderVehicleHelper.HALF_PLAYER_WIDTH > pos.getZ() + 0.01 && entity.getZ() - RenderVehicleHelper.HALF_PLAYER_WIDTH < pos.getZ() + 0.24;
					break;
				case EAST:
					inDoorHitbox = entity.getX() + RenderVehicleHelper.HALF_PLAYER_WIDTH > pos.getX() + 1 - 0.24 && entity.getX() - RenderVehicleHelper.HALF_PLAYER_WIDTH < pos.getX() + 1 - 0.01;
					break;
				case SOUTH:
					inDoorHitbox = entity.getZ() + RenderVehicleHelper.HALF_PLAYER_WIDTH > pos.getZ() + 1 - 0.24 && entity.getZ() - RenderVehicleHelper.HALF_PLAYER_WIDTH < pos.getZ() + 1 - 0.01;
					break;
				case WEST:
					inDoorHitbox = entity.getX() + RenderVehicleHelper.HALF_PLAYER_WIDTH > pos.getX() + 0.01 && entity.getX() - RenderVehicleHelper.HALF_PLAYER_WIDTH < pos.getX() + 0.24;
					break;
				default:
					inDoorHitbox = false;
			}

			if (inDoorHitbox) {
				final boolean southWest = facing == Direction.SOUTH || facing == Direction.WEST;
				final boolean side = IBlock.getStatePropertySafe(state, SIDE) == EnumSide.RIGHT;
				final double doorBlockedAmount;

				switch (facing) {
					case NORTH:
					case SOUTH:
						doorBlockedAmount = Utilities.isBetween(entity.getX(), pos.getX(), pos.getX() + 1) ? ((side == southWest) ? pos.getX() + 1 - entity.getX() : entity.getX() - pos.getX()) + RenderVehicleHelper.HALF_PLAYER_WIDTH : 0;
						break;
					case EAST:
					case WEST:
						doorBlockedAmount = Utilities.isBetween(entity.getZ(), pos.getZ(), pos.getZ() + 1) ? ((side == southWest) ? pos.getZ() + 1 - entity.getZ() : entity.getZ() - pos.getZ()) + RenderVehicleHelper.HALF_PLAYER_WIDTH : 0;
						break;
					default:
						doorBlockedAmount = 0;
				}

				if (doorBlockedAmount > 0) {
					// TODO
				}
			}
		}
	}

	@Nonnull
	@Override
	public BlockRenderType getRenderType2(BlockState state) {
		return BlockRenderType.getEntityblockAnimatedMapped();
	}

	@Override
	public void addBlockProperties(List<HolderBase<?>> properties) {
		properties.add(END);
		properties.add(FACING);
		properties.add(HALF);
		properties.add(SIDE);
		properties.add(UNLOCKED);
	}

	private static void lockDoor(World world, BlockPos pos, BlockState state, boolean unlocked) {
		final Direction facing = IBlock.getStatePropertySafe(state, FACING);
		if (state.getBlock().data instanceof TripleHorizontalBlock) {
			final boolean isCenter = IBlock.getStatePropertySafe(state, TripleHorizontalBlock.CENTER);
			final EnumSide declaredSide = IBlock.getStatePropertySafe(state, SIDE);
			final Direction cw = facing.rotateYClockwise();
			final Direction ccw = facing.rotateYCounterclockwise();
			if (isCenter) {
				setUnlockedIfSameDoor(world, pos.offset(cw), state, unlocked);
				setUnlockedIfSameDoor(world, pos.offset(ccw), state, unlocked);
			} else {
				final Direction inward = declaredSide == EnumSide.LEFT ? cw : ccw;
				setUnlockedIfSameDoor(world, pos.offset(inward), state, unlocked);
				setUnlockedIfSameDoor(world, pos.offset(inward, 2), state, unlocked);
			}
		} else {
			final Direction partnerDir = resolvePartnerDirection(pos, state, world::getBlockState);
			final BlockPos partnerPos = pos.offset(partnerDir);
			final BlockState partnerState = world.getBlockState(partnerPos);
			if (isMatchingDoorLeaf(state, partnerState, false)) {
				world.setBlockState(partnerPos, partnerState.with(new Property<>(UNLOCKED.data), unlocked));
			}
		}

		world.setBlockState(pos, state.with(new Property<>(UNLOCKED.data), unlocked));
	}

	private static void setUnlockedIfSameDoor(World world, BlockPos targetPos, BlockState selfState, boolean unlocked) {
		final BlockState targetState = world.getBlockState(targetPos);
		if (targetState.isOf(selfState.getBlock())
				&& IBlock.getStatePropertySafe(selfState, FACING) == IBlock.getStatePropertySafe(targetState, FACING)
				&& IBlock.getStatePropertySafe(selfState, HALF) == IBlock.getStatePropertySafe(targetState, HALF)) {
			world.setBlockState(targetPos, targetState.with(new Property<>(UNLOCKED.data), unlocked));
		}
	}

	@Nullable
	private static BlockEntityBase getBottomBlockEntity(@Nullable World world, BlockPos pos) {
		final BlockEntity blockEntity = world == null ? null : world.getBlockEntity(pos.down(IBlock.getStatePropertySafe(world.getBlockState(pos), HALF) == DoubleBlockHalf.UPPER ? 1 : 0));
		return blockEntity != null && blockEntity.data instanceof BlockEntityBase ? (BlockEntityBase) blockEntity.data : null;
	}

	public static abstract class BlockEntityBase extends BlockEntityExtension implements IGui {

		private double doorValue;
		private double doorOverrideValue;
		private int doorTarget;

		private static final int REDSTONE_DETECT_DEPTH = 3;

		public BlockEntityBase(BlockEntityType<?> type, BlockPos pos, BlockState state) {
			super(type, pos, state);
		}

		public void setDoorValue(double vehicleDoorValue) {
			final BlockEntityBase blockEntityBase = getBottomBlockEntity(getWorld2(), getPos2());
			if (blockEntityBase != null) {
				blockEntityBase.doorValue = Utilities.clamp(vehicleDoorValue, 0, 1);
				blockEntityBase.doorTarget = 1;
			}
		}

		public double getDoorValue() {
			final World world = getWorld2();
			final BlockPos pos = getPos2();
			final BlockState state = getCachedState2();
			final Direction otherDirection = resolvePartnerDirection(pos, state, world == null ? null : world::getBlockState);
			final BlockEntityBase blockEntityBase1 = getBottomBlockEntity(world, pos);
			final BlockEntityBase blockEntityBase2 = getBottomBlockEntity(world, pos.offset(otherDirection));
			return Math.max(blockEntityBase1 == null ? 0 : blockEntityBase1.doorValue, blockEntityBase2 == null ? 0 : blockEntityBase2.doorValue);
		}

		public void tick(float tickDelta) {
			final World world = getWorld2();
			if (world == null) {
				return;
			}

			// Only tick the bottom blocks
			if (IBlock.getStatePropertySafe(getCachedState2(), HALF) == DoubleBlockHalf.UPPER) {
				return;
			}

			if (receivedRedstonePower(world, getPos2(), getCachedState2())) {
				doorTarget = 2;
			}

			final double millisElapsed = tickDelta * 20;

			if (doorTarget == 2) {
				doorValue = Math.min(1, doorValue + millisElapsed / Vehicle.DOOR_MOVE_TIME * 2);
			}

			if (doorTarget >= 0) {
				doorTarget--;
			} else {
				doorValue = Math.max(doorOverrideValue, doorValue - millisElapsed / Vehicle.DOOR_MOVE_TIME * 2);
			}

			doorOverrideValue = 0;
		}

		private static boolean receivedRedstonePower(World world, BlockPos pos, BlockState state) {
			if (!IBlock.getStatePropertySafe(state, UNLOCKED)) {
				return false;
			}

			final Direction otherDirection = resolvePartnerDirection(pos, state, world::getBlockState);

			for (int i = 2; i <= REDSTONE_DETECT_DEPTH; i++) {
				final BlockPos checkPos = pos.down(i);
				final boolean emit = world.isEmittingRedstonePower(checkPos, Direction.UP);
				final boolean emitNearby = world.isEmittingRedstonePower(checkPos.offset(otherDirection), Direction.UP);
				if (emit || emitNearby) {
					return true;
				}
			}

			return false;
		}
	}
}