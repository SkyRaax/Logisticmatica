package com.logisticmatica.share;

import java.util.UUID;
import javax.annotation.Nullable;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import com.logisticmatica.Logisticmatica;

/**
 * One versioned, bounded envelope for every client-to-server sharing action.
 *
 * <p>The action is kept as its raw wire id so a packet from a different mod version always decodes;
 * the receiver answers unknown ids with a protocol error instead of failing inside the network codec.
 * The body array is owned by the payload and is never copied again after construction.
 */
public record ServerboundSharePayload(
		int protocolVersion,
		int actionId,
		UUID requestId,
		byte[] body) implements CustomPacketPayload {
	public static final Type<ServerboundSharePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(Logisticmatica.MOD_ID, "sharing_c2s_v1"));

	public static final StreamCodec<RegistryFriendlyByteBuf, ServerboundSharePayload> CODEC = StreamCodec.of(
			(buffer, payload) -> payload.write(buffer),
			ServerboundSharePayload::read);

	public static ServerboundSharePayload of(ShareProtocol.ServerboundAction action, byte[] body) {
		return new ServerboundSharePayload(ShareProtocol.VERSION, action.ordinal(), UUID.randomUUID(), body);
	}

	public static ServerboundSharePayload empty(ShareProtocol.ServerboundAction action) {
		return of(action, new byte[0]);
	}

	/** The decoded action, or null when the sender uses a protocol with unknown action ids. */
	@Nullable
	public ShareProtocol.ServerboundAction action() {
		return ShareProtocol.ServerboundAction.byIdOrNull(this.actionId);
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	private void write(RegistryFriendlyByteBuf buffer) {
		buffer.writeVarInt(this.protocolVersion);
		buffer.writeVarInt(this.actionId);
		buffer.writeUUID(this.requestId);
		buffer.writeByteArray(this.body);
	}

	private static ServerboundSharePayload read(RegistryFriendlyByteBuf buffer) {
		int protocolVersion = buffer.readVarInt();
		int actionId = buffer.readVarInt();
		UUID requestId = buffer.readUUID();
		byte[] body = buffer.readByteArray(ShareProtocol.MAX_ENVELOPE_BYTES);
		return new ServerboundSharePayload(protocolVersion, actionId, requestId, body);
	}
}
