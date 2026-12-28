package org.mtr.mod.packet;

import org.mtr.mapping.registry.PacketHandler;
import org.mtr.mapping.tool.PacketBufferReceiver;
import org.mtr.mapping.tool.PacketBufferSender;
import org.mtr.mod.announcement.AnnouncementFacts;
import org.mtr.mod.announcement.AnnouncementManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * What a passenger sees or hears before the next stop. The messages are sent first; the voice follows when all of it is ready.
 */
public final class PacketAnnouncement extends PacketHandler {

	private final long requestId;
	private final List<AnnouncementFacts.Message> messages;
	private final String narration;
	private final int gapMillis;
	private final List<AnnouncementManager.Clip> clips;

	public PacketAnnouncement(PacketBufferReceiver packetBufferReceiver) {
		requestId = packetBufferReceiver.readLong();
		messages = new ArrayList<>();
		final int messageCount = packetBufferReceiver.readInt();
		for (int i = 0; i < messageCount; i++) {
			final String text = packetBufferReceiver.readString();
			messages.add(new AnnouncementFacts.Message(text, packetBufferReceiver.readBoolean() ? packetBufferReceiver.readInt() : null));
		}
		narration = packetBufferReceiver.readString();
		gapMillis = packetBufferReceiver.readInt();
		clips = new ArrayList<>();
		final int clipCount = packetBufferReceiver.readInt();
		for (int i = 0; i < clipCount; i++) {
			final String hash = packetBufferReceiver.readString();
			clips.add(new AnnouncementManager.Clip(hash, packetBufferReceiver.readLong()));
		}
	}

	private PacketAnnouncement(long requestId, List<AnnouncementFacts.Message> messages, String narration, int gapMillis, List<AnnouncementManager.Clip> clips) {
		this.requestId = requestId;
		this.messages = messages;
		this.narration = narration;
		this.gapMillis = gapMillis;
		this.clips = clips;
	}

	/**
	 * Sent when a player joins: the server makes the announcements, so the game does not have to.
	 */
	public static PacketAnnouncement supported() {
		return new PacketAnnouncement(0, Collections.emptyList(), "", 0, Collections.emptyList());
	}

	public static PacketAnnouncement messages(long requestId, List<AnnouncementFacts.Message> messages) {
		return new PacketAnnouncement(requestId, messages, "", 0, Collections.emptyList());
	}

	/**
	 * @param narration a text for the narrator of the player's computer
	 */
	public static PacketAnnouncement narration(long requestId, String narration) {
		return new PacketAnnouncement(requestId, Collections.emptyList(), narration, 0, Collections.emptyList());
	}

	public static PacketAnnouncement voice(long requestId, int gapMillis, List<AnnouncementManager.Clip> clips) {
		return new PacketAnnouncement(requestId, Collections.emptyList(), "", gapMillis, clips);
	}

	@Override
	public void write(PacketBufferSender packetBufferSender) {
		packetBufferSender.writeLong(requestId);
		packetBufferSender.writeInt(messages.size());
		messages.forEach(message -> {
			packetBufferSender.writeString(message.text);
			packetBufferSender.writeBoolean(message.color != null);
			if (message.color != null) {
				packetBufferSender.writeInt(message.color);
			}
		});
		packetBufferSender.writeString(narration);
		packetBufferSender.writeInt(gapMillis);
		packetBufferSender.writeInt(clips.size());
		clips.forEach(clip -> {
			packetBufferSender.writeString(clip.hash);
			packetBufferSender.writeLong(clip.millis);
		});
	}

	@Override
	public void runClient() {
		ClientPacketHelper.handleAnnouncement(requestId, messages, narration, gapMillis, clips);
	}
}
