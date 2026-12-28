package org.mtr.mod.packet;

import org.mtr.mapping.holder.MinecraftServer;
import org.mtr.mapping.holder.ServerPlayerEntity;
import org.mtr.mapping.registry.PacketHandler;
import org.mtr.mapping.tool.PacketBufferReceiver;
import org.mtr.mapping.tool.PacketBufferSender;
import org.mtr.mod.Init;
import org.mtr.mod.announcement.AnnouncementManager;

/**
 * Sent by a passenger's game when the next stop should be announced. Answered with {@link PacketAnnouncement}.
 */
public final class PacketRequestAnnouncement extends PacketHandler {

	private final long requestId;
	private final long routeId;
	private final long throughRouteId;
	private final long stationId;
	private final long platformId;
	private final boolean includeVoice;

	public PacketRequestAnnouncement(PacketBufferReceiver packetBufferReceiver) {
		requestId = packetBufferReceiver.readLong();
		routeId = packetBufferReceiver.readLong();
		throughRouteId = packetBufferReceiver.readLong();
		stationId = packetBufferReceiver.readLong();
		platformId = packetBufferReceiver.readLong();
		includeVoice = packetBufferReceiver.readBoolean();
	}

	public PacketRequestAnnouncement(long requestId, long routeId, long throughRouteId, long stationId, long platformId, boolean includeVoice) {
		this.requestId = requestId;
		this.routeId = routeId;
		this.throughRouteId = throughRouteId;
		this.stationId = stationId;
		this.platformId = platformId;
		this.includeVoice = includeVoice;
	}

	@Override
	public void write(PacketBufferSender packetBufferSender) {
		packetBufferSender.writeLong(requestId);
		packetBufferSender.writeLong(routeId);
		packetBufferSender.writeLong(throughRouteId);
		packetBufferSender.writeLong(stationId);
		packetBufferSender.writeLong(platformId);
		packetBufferSender.writeBoolean(includeVoice);
	}

	@Override
	public void runServer(MinecraftServer minecraftServer, ServerPlayerEntity serverPlayerEntity) {
		final AnnouncementManager announcementManager = Init.getAnnouncementManager();
		if (announcementManager != null) {
			announcementManager.announce(minecraftServer, serverPlayerEntity, requestId, routeId, throughRouteId, stationId, platformId, includeVoice);
		}
	}
}
