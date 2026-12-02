package com.logisticmatica.share;

import java.util.UUID;
import javax.annotation.Nullable;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import com.logisticmatica.Logisticmatica;

/**
 * One versioned, bounded envelope for every server-to-client sharing event.
 *
 * <p>The event is kept as its raw wire id so a packet from a different mod version always decodes and
 * can never disconnect the player. The body array is owned by the payload and is not copied again.
 */
public record ClientboundSharePayload(
		int protocolVersion,
		int eventId,
		UUID requestId,
		byte[] body) implements CustomPacketPayload {
	public static final Type<ClientboundSharePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(Logisticmatica.MOD_ID, "sharing_s2c_v1"));

	public static final StreamCodec<RegistryFriendlyByteBuf, ClientboundSharePayload> CODEC = StreamCodec.of(
			(buffer, payload) -> payload.write(buffer),
			ClientboundSharePayload::read);

	public static ClientboundSharePayload of(ShareProtocol.ClientboundEvent event, UUID requestId, byte[] body) {
		return new ClientboundSharePayload(ShareProtocol.VERSION, event.ordinal(), requestId, body);
	}

	/** The decoded event, or null when the sender uses a protocol with unknown event ids. */
	@Nullable
	public ShareProtocol.ClientboundEvent event() {
		return ShareProtocol.ClientboundEvent.byIdOrNull(this.eventId);
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	private void write(RegistryFriendlyByteBuf buffer) {
		buffer.writeVarInt(this.protocolVersion);
		buffer.writeVarInt(this.eventId);
		buffer.writeUUID(this.requestId);
		buffer.writeByteArray(this.body);
	}

	private static ClientboundSharePayload read(RegistryFriendlyByteBuf buffer) {
		int protocolVersion = buffer.readVarInt();
		int eventId = buffer.readVarInt();
		UUID requestId = buffer.readUUID();
		byte[] body = buffer.readByteArray(ShareProtocol.MAX_ENVELOPE_BYTES);
		return new ClientboundSharePayload(protocolVersion, eventId, requestId, body);
	}
}
