package org.mtr.mod.packet;

import org.mtr.core.data.Lift;
import org.mtr.core.data.TransportMode;
import org.mtr.mapping.holder.*;
import org.mtr.mapping.mapper.ScreenExtension;
import org.mtr.mod.Init;
import org.mtr.mod.announcement.AnnouncementFacts;
import org.mtr.mod.announcement.AnnouncementManager;
import org.mtr.mod.block.*;
import org.mtr.mod.client.AnnouncementClient;
import org.mtr.mod.client.MinecraftClientData;
import org.mtr.mod.screen.*;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Since packets are registered serverside, they will fail if any client classes are used (e.g. screens).
 */
public final class ClientPacketHelper {
	private static Consumer<PacketRouteAssetManifest.ManifestPayload> routeAssetManifestHandler = payload -> { };
	private static Consumer<PacketRouteAssetChunk.ChunkPayload> routeAssetChunkHandler = payload -> { };
	private static Consumer<PacketFetchDestinationSignArrivals.ResponsePayload> destinationSignArrivalsHandler = payload -> { };
	private static Runnable mtrServerDetectedHandler = () -> { };

	public static void setMtrServerDetectedHandler(Runnable handler) {
		mtrServerDetectedHandler = handler == null ? () -> { } : handler;
	}

	public static void notifyMtrServerDetected() {
		mtrServerDetectedHandler.run();
	}

	public static void setRouteAssetManifestHandler(Consumer<PacketRouteAssetManifest.ManifestPayload> handler) {
		routeAssetManifestHandler = handler;
	}

	public static void handleRouteAssetManifest(PacketRouteAssetManifest.ManifestPayload manifestPayload) {
		routeAssetManifestHandler.accept(manifestPayload);
	}

	public static void setRouteAssetChunkHandler(Consumer<PacketRouteAssetChunk.ChunkPayload> handler) {
		routeAssetChunkHandler = handler;
	}

	public static void handleRouteAssetChunk(PacketRouteAssetChunk.ChunkPayload chunkPayload) {
		routeAssetChunkHandler.accept(chunkPayload);
	}

	public static void setDestinationSignArrivalsHandler(Consumer<PacketFetchDestinationSignArrivals.ResponsePayload> handler) {
		destinationSignArrivalsHandler = handler;
	}

	public static void handleDestinationSignArrivals(PacketFetchDestinationSignArrivals.ResponsePayload payload) {
		destinationSignArrivalsHandler.accept(payload);
	}

	public static void handleAnnouncement(long requestId, List<AnnouncementFacts.Message> messages, String narration, int gapMillis, List<AnnouncementManager.Clip> clips) {
		AnnouncementClient.INSTANCE.handleAnnouncement(requestId, messages, narration, gapMillis, clips);
	}

	public static void handleAnnouncementClip(String hash, byte[] bytes) {
		AnnouncementClient.INSTANCE.handleClip(hash, bytes);
	}

	public static void openBlockEntityScreen(BlockPos blockPos) {
		getBlockEntity(blockPos, blockEntity -> {
			if (blockEntity.data instanceof BlockTrainAnnouncer.BlockEntity) {
				openScreen(new TrainAnnouncerScreen(blockPos, (BlockTrainAnnouncer.BlockEntity) blockEntity.data), screenExtension -> screenExtension instanceof TrainAnnouncerScreen);
			} else if (blockEntity.data instanceof BlockTrainScheduleSensor.BlockEntity) {
				openScreen(new TrainScheduleSensorScreen(blockPos, (BlockTrainScheduleSensor.BlockEntity) blockEntity.data), screenExtension -> screenExtension instanceof TrainScheduleSensorScreen);
			} else if (blockEntity.data instanceof BlockTrainSensorBase.BlockEntityBase) {
				openScreen(new TrainBasicSensorScreen(blockPos), screenExtension -> screenExtension instanceof TrainBasicSensorScreen);
			} else if (blockEntity.data instanceof BlockRouteSignBase.BlockEntityBase) {
				openScreen(new RouteSignConfigScreen(blockPos), screenExtension -> screenExtension instanceof RouteSignConfigScreen);
			} else if (blockEntity.data instanceof BlockRailwaySign.BlockEntity) {
				openScreen(new RailwaySignScreen(blockPos), screenExtension -> screenExtension instanceof RailwaySignScreen);
			} else if (blockEntity.data instanceof BlockLiftTrackFloor.BlockEntity) {
				openScreen(new LiftTrackFloorScreen(blockPos, (BlockLiftTrackFloor.BlockEntity) blockEntity.data), screenExtension -> screenExtension instanceof LiftTrackFloorScreen);
			} else if (blockEntity.data instanceof BlockSignalBase.BlockEntityBase) {
				openScreen(new SignalColorScreen(blockPos, (BlockSignalBase.BlockEntityBase) blockEntity.data), screenExtension -> screenExtension instanceof SignalColorScreen);
			} else if (blockEntity.data instanceof BlockDriverKeyDispenser.BlockEntity) {
				openScreen(new DriverKeyDispenserScreen(blockPos, (BlockDriverKeyDispenser.BlockEntity) blockEntity.data), screenExtension -> screenExtension instanceof DriverKeyDispenserScreen);
			} else if (blockEntity.data instanceof BlockEyeCandy.BlockEntity) {
				openScreen(new EyeCandyScreen(blockPos, (BlockEyeCandy.BlockEntity) blockEntity.data), screenExtension -> screenExtension instanceof EyeCandyScreen);
			}
		});
	}

	public static void openDestinationSignScreen(BlockPos blockPos) {
		getBlockEntity(blockPos, blockEntity -> {
			if (blockEntity.data instanceof BlockDestinationSign.BlockEntity) {
				openScreen(new DestinationSignConfigScreen(blockPos), screenExtension -> screenExtension instanceof DestinationSignConfigScreen);
			}
		});
	}

	public static void openDashboardScreen(TransportMode transportMode, PacketOpenDashboardScreen.ScreenType screenType, long id) {
		switch (screenType) {
			case STATION:
				openScreen(new EditStationScreen(MinecraftClientData.getDashboardInstance().stationIdMap.get(id), new DashboardScreen(transportMode)), screenExtension -> screenExtension instanceof EditStationScreen);
				break;
			case DEPOT:
				openScreen(new EditDepotScreen(MinecraftClientData.getDashboardInstance().depotIdMap.get(id), transportMode, new DashboardScreen(transportMode)), screenExtension -> screenExtension instanceof EditDepotScreen);
				break;
			case PLATFORM:
				openScreen(new PlatformScreen(MinecraftClientData.getDashboardInstance().platformIdMap.get(id), transportMode, new DashboardScreen(transportMode)), screenExtension -> screenExtension instanceof PlatformScreen);
				break;
			case SIDING:
				openScreen(new SidingScreen(MinecraftClientData.getDashboardInstance().sidingIdMap.get(id), transportMode, new DashboardScreen(transportMode)), screenExtension -> screenExtension instanceof SidingScreen);
				break;
			default:
				openScreen(new DashboardScreen(transportMode), screenExtension -> screenExtension instanceof DashboardScreen);
				break;
		}
	}

	public static void openLiftCustomizationScreen(BlockPos blockPos) {
		for (final Lift lift : MinecraftClientData.getInstance().lifts) {
			if (lift.getFloorIndex(Init.blockPosToPosition(blockPos)) >= 0) {
				MinecraftClient.getInstance().openScreen(new Screen(new LiftCustomizationScreen(lift)));
				break;
			}
		}
	}

	public static void openPIDSConfigScreen(BlockPos blockPos, int maxArrivals) {
		getBlockEntity(blockPos, blockEntity -> {
			if (blockEntity.data instanceof BlockPIDSBase.BlockEntityBase) {
				openScreen(new PIDSConfigScreen(blockPos, maxArrivals), screenExtension -> screenExtension instanceof PIDSConfigScreen);
			}
		});
	}

	public static void openRailShapeModifierScreen(String railId) {
		openScreen(new RailModifierScreen(railId), screenExtension -> screenExtension instanceof RailModifierScreen);
	}

	public static void openTicketMachineScreen(int balance) {
		openScreen(new TicketMachineScreen(balance), screenExtension -> screenExtension instanceof TicketMachineScreen);
	}

	private static void openScreen(ScreenExtension screenExtension, Predicate<ScreenExtension> isInstance) {
		final MinecraftClient minecraftClient = MinecraftClient.getInstance();
		final Screen screen = minecraftClient.getCurrentScreenMapped();
		if (screen == null || screen.data instanceof ScreenExtension && !isInstance.test((ScreenExtension) screen.data)) {
			minecraftClient.openScreen(new Screen(screenExtension));
		}
	}

	private static void getBlockEntity(BlockPos blockPos, Consumer<BlockEntity> consumer) {
		final ClientWorld clientWorld = MinecraftClient.getInstance().getWorldMapped();
		if (clientWorld != null) {
			final BlockEntity blockEntity = clientWorld.getBlockEntity(blockPos);
			if (blockEntity != null) {
				consumer.accept(blockEntity);
			}
		}
	}
}
