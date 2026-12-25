package com.vantablack4.headdb;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.mojang.serialization.Dynamic;
import io.github.silentdevelopment.headdb.model.Head;
import io.github.silentdevelopment.headdb.model.HeadId;
import io.github.silentdevelopment.headdb.model.HeadTexture;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.SharedConstants;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;

/**
 * Heads from the live world keep their texture, name and lore. The files in {@code mod_headdb_gametest} were written on
 * Minecraft 26.1.2 by mod-headdb 0.2.9 with the same {@link TestHeads}.
 */
public final class SavedHeadsGameTests {
    private static final int DATA_VERSION_26_1_2 = 4790;

    /** Heads in inventories and chests: they load as the very stack a command gives today, so both still pile up together. */
    @GameTest
    public void headsStoredOn2612EqualTheOnesGivenNow(GameTestHelper helper) throws IOException {
        ServerLevel level = helper.getLevel();
        CompoundTag saved = nbt("items-26.1.2.nbt");
        helper.assertValueEqual(saved.getIntOr("DataVersion", -1), DATA_VERSION_26_1_2, "data version of the saved items");
        int current = SharedConstants.getCurrentVersion().dataVersion().version();
        helper.assertTrue(current > DATA_VERSION_26_1_2, "nothing to upgrade");
        var ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        for (Map.Entry<String, ItemStack> head : TestHeads.stacks().entrySet()) {
            Tag tag = saved.get(head.getKey());
            Tag upgraded = DataFixers.getDataFixer()
                .update(References.ITEM_STACK, new Dynamic<>(NbtOps.INSTANCE, tag), DATA_VERSION_26_1_2, current).getValue();
            ItemStack loaded = ItemStack.CODEC.parse(ops, upgraded).getOrThrow();
            helper.assertTrue(ItemStack.matches(loaded, head.getValue()), head.getKey() + ": " + TestHeads.text(level, loaded));
            helper.assertTrue(ItemStack.matches(ItemStack.CODEC.parse(ops, tag).getOrThrow(), head.getValue()),
                head.getKey() + " read without the upgrade");
        }
        helper.succeed();
    }

    /** What is written now reads exactly as on 26.1.2, and reaches the client whole. */
    @GameTest
    public void newHeadsAreWrittenAndSentAsBefore(GameTestHelper helper) throws IOException {
        ServerLevel level = helper.getLevel();
        List<String> texts = TestHeads.stacks().values().stream().map(stack -> TestHeads.text(level, stack)).toList();
        assertSame(helper, "heads", texts, lines("stacks.txt"));
        for (ItemStack stack : TestHeads.stacks().values()) {
            RegistryFriendlyByteBuf wire = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
            ItemStack.STREAM_CODEC.encode(wire, stack);
            ItemStack received = ItemStack.STREAM_CODEC.decode(wire);
            helper.assertTrue(ItemStack.matches(received, stack), "sent " + TestHeads.text(level, stack) + ", received " + TestHeads.text(level, received));
        }
        helper.succeed();
    }

    /** The order of a set changes with every start; the lore must not, or equal heads do not pile up. */
    @GameTest
    public void theLoreNamesTheTagsInOrder(GameTestHelper helper) {
        Head head = new Head(HeadId.remote(1), "Helm", new HeadTexture("abcdef123456"), "humans",
            Set.of("medieval", "helmet", "armor", "knight", "steel", "war"), Set.of());
        var lines = new FabricHeadItemFactory().remoteHead(head, 1).get(DataComponents.LORE).lines();
        helper.assertValueEqual(lines.getLast().getString(), "Tags: armor, helmet, knight, medieval, steel, war", "tags in the lore");
        helper.succeed();
    }

    /** Through the real door: the chunk lies in the region storage and the server loads and upgrades it. */
    @GameTest(maxTicks = 100)
    public void placedHeadsAndAChestLoadFromA2612Chunk(GameTestHelper helper) throws IOException {
        ServerLevel level = helper.getLevel();
        CompoundTag saved = nbt("chunk-26.1.2.nbt");
        helper.assertValueEqual(NbtUtils.getDataVersion(saved, -1), DATA_VERSION_26_1_2, "data version of the saved chunk");
        ChunkPos chunk = new ChunkPos(TestHeads.FIRST.getX() >> 4, TestHeads.FIRST.getZ() >> 4);
        helper.assertFalse(level.hasChunk(chunk.x(), chunk.z()), "the chunk was already there");
        level.getChunkSource().chunkMap.write(chunk, saved).join();

        level.getChunk(chunk.x(), chunk.z());
        List<String> expected = lines("placed.txt");
        helper.assertValueEqual(expected.stream().filter(line -> line.startsWith("  owner {")).count(), 8L, "recorded heads with an owner");
        assertSame(helper, "placed heads", TestHeads.placed(level), expected);
        helper.succeed();
    }

    /** The catalog, its pages and the search look slot for slot as they did. */
    @GameTest(maxTicks = 100)
    public void theMenuShowsWhatItShowedOn2612(GameTestHelper helper) throws IOException {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        List<String> menus = TestHeads.menus(helper.getLevel(), player);
        helper.getLevel().getServer().getPlayerList().remove(player);
        assertSame(helper, "menu", menus, lines("menus.txt"));
        helper.succeed();
    }

    private static void assertSame(GameTestHelper helper, String what, List<String> actual, List<String> expected) {
        for (int i = 0; i < Math.min(actual.size(), expected.size()); i++) {
            if (!actual.get(i).equals(expected.get(i))) {
                throw helper.assertionException(Component.literal(what + ", line " + (i + 1) + ": is " + actual.get(i) + ", was " + expected.get(i)));
            }
        }
        helper.assertValueEqual(actual.size(), expected.size(), what + ": number of lines");
    }

    private static List<String> lines(String name) throws IOException {
        try (InputStream in = resource(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    private static CompoundTag nbt(String name) throws IOException {
        try (InputStream in = resource(name)) {
            return NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
        }
    }

    private static InputStream resource(String name) {
        InputStream in = SavedHeadsGameTests.class.getResourceAsStream("/mod_headdb_gametest/" + name);
        if (in == null) {
            throw new IllegalStateException("no such file: " + name);
        }
        return in;
    }
}
