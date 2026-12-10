package com.battlenexus.fabric.cobblemon;

import com.cobblemon.mod.common.pokemon.Pokemon;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Converts Cobblemon Pokémon to and from the snapshot payload format
 * ({@code cobblemon-nbt-v1}: Cobblemon's own {@code saveToNBT} output, GZIP-compressed NBT).
 *
 * Verified against Cobblemon 1.8.4: {@code Pokemon.saveToNBT(RegistryAccess, CompoundTag)} and
 * {@code Pokemon.loadFromNBT(RegistryAccess, CompoundTag)}.
 */
public final class PokemonCodec {
    /** Upper bound for a decoded payload, so a crafted snapshot cannot exhaust memory. */
    private static final long MAX_NBT_BYTES = 2L * 1024 * 1024;

    private PokemonCodec() {}

    public static byte[] encode(Pokemon pokemon, RegistryAccess registries) {
        CompoundTag tag = pokemon.saveToNBT(registries, new CompoundTag());
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            NbtIo.writeCompressed(tag, out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to encode Pokémon NBT", e);
        }
    }

    /** Decodes a payload into a brand-new {@link Pokemon} that is not attached to any store or player. */
    public static Pokemon decode(byte[] payload, RegistryAccess registries) {
        CompoundTag tag;
        try {
            tag = NbtIo.readCompressed(new ByteArrayInputStream(payload), NbtAccounter.create(MAX_NBT_BYTES));
        } catch (IOException e) {
            throw new UncheckedIOException("failed to decode Pokémon NBT", e);
        }
        return new Pokemon().loadFromNBT(registries, tag);
    }
}
