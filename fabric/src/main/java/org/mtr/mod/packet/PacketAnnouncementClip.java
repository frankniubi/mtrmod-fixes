package org.mtr.mod.packet;

import org.mtr.mapping.holder.MinecraftServer;
import org.mtr.mapping.holder.ServerPlayerEntity;
import org.mtr.mapping.registry.PacketHandler;
import org.mtr.mapping.tool.PacketBufferReceiver;
import org.mtr.mapping.tool.PacketBufferSender;
import org.mtr.mod.Init;
import org.mtr.mod.announcement.AnnouncementManager;

/**
 * Asks for an announcement clip by its hash, and is answered with its bytes.
 */
public final class PacketAnnouncementClip extends PacketHandler {

	private final String hash;
	private final byte[] bytes;

	private static final int MAX_BYTES = 4 * 1024 * 1024;

	public PacketAnnouncementClip(PacketBufferReceiver packetBufferReceiver) {
		hash = packetBufferReceiver.readString();
		final int length = packetBufferReceiver.readInt();
		if (length < 0 || length > MAX_BYTES) {
			throw new IllegalArgumentException("Announcement clip is too long");
		}
		bytes = new byte[length];
		for (int i = 0; i < length; i += Long.BYTES) {
			final long data = packetBufferReceiver.readLong();
			for (int j = 0; j < Long.BYTES && i + j < length; j++) {
				bytes[i + j] = (byte) (data >> j * 8);
			}
		}
	}

	public PacketAnnouncementClip(String hash) {
		this(hash, new byte[0]);
	}

	public PacketAnnouncementClip(String hash, byte[] bytes) {
		this.hash = hash;
		this.bytes = bytes;
	}

	@Override
	public void write(PacketBufferSender packetBufferSender) {
		packetBufferSender.writeString(hash);
		packetBufferSender.writeInt(bytes.length);
		for (int i = 0; i < bytes.length; i += Long.BYTES) {
			long data = 0;
			for (int j = 0; j < Long.BYTES && i + j < bytes.length; j++) {
				data |= (bytes[i + j] & 0xFFL) << j * 8;
			}
			packetBufferSender.writeLong(data);
		}
	}

	@Override
	public void runServer(MinecraftServer minecraftServer, ServerPlayerEntity serverPlayerEntity) {
		final AnnouncementManager announcementManager = Init.getAnnouncementManager();
		if (announcementManager != null) {
			announcementManager.sendClip(serverPlayerEntity, hash);
		}
	}

	@Override
	public void runClient() {
		ClientPacketHelper.handleAnnouncementClip(hash, bytes);
	}
}
