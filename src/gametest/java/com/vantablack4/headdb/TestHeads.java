package com.vantablack4.headdb;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

import io.github.silentdevelopment.headdb.core.database.DatabaseSnapshot;
import io.github.silentdevelopment.headdb.core.database.DefaultHeadDatabase;
import io.github.silentdevelopment.headdb.core.database.revocation.RevocationSet;
import io.github.silentdevelopment.headdb.database.DatabaseSource;
import io.github.silentdevelopment.headdb.model.Head;
import io.github.silentdevelopment.headdb.model.HeadCategory;
import io.github.silentdevelopment.headdb.model.HeadCollection;
import io.github.silentdevelopment.headdb.model.HeadId;
import io.github.silentdevelopment.headdb.model.HeadTag;
import io.github.silentdevelopment.headdb.model.HeadTexture;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A small database and the facts about it that a player sees. This file is the same in the recorder that ran on
 * Minecraft 26.1.2 with mod-headdb 0.2.9 and wrote the files in {@code mod_headdb_gametest}.
 */
final class TestHeads {
    /** A place no other test touches; the recorded chunk starts here. */
    static final BlockPos FIRST = new BlockPos(4096, 100, 4096);
    static final String PLAYER_NAME = "Notch";
    static final String PLAYER_UUID = "069a79f4-44e9-4726-a5be-fca90e38aaf5";

    private static final FabricHeadItemFactory FACTORY = new FabricHeadItemFactory();

    private TestHeads() {
    }

    /** 30 heads, so the catalog has a second page. At most one tag each: the order of a set changes with every start. */
    static List<Head> heads() {
        List<Head> heads = new ArrayList<>();
        for (int id = 1; id <= 30; id++) {
            heads.add(new Head(HeadId.remote(id), id % 3 == 0 ? "Şövalye Miğferi " + id : "Oak Crate " + id,
                new HeadTexture(String.format("%064x", 0xabcdef123456789L * id)), id % 3 == 0 ? "humans" : "blocks",
                id % 2 == 0 ? Set.of("medieval") : Set.of(), id == 3 ? Set.of("knights") : Set.of()));
        }
        return heads;
    }

    static HeadDbDatabaseService database() {
        HeadDbDatabaseService service = HeadDbDatabaseService.create(HeadDbConfig.load(), VantablackHeadDbMod.LOGGER);
        ((DefaultHeadDatabase) service.database()).replace(new DatabaseSnapshot("test", "full", DatabaseSource.REMOTE,
            Instant.parse("2026-01-01T00:00:00Z"), heads(),
            List.of(new HeadCategory("blocks", "Blocks", ""), new HeadCategory("humans", "Humans", "")),
            List.of(new HeadTag("medieval", "Medieval", "")), List.of(new HeadCollection("knights", "Knights", "")),
            RevocationSet.empty()));
        return service;
    }

    /** Every kind of head the commands hand out. */
    static Map<String, ItemStack> stacks() {
        Map<String, ItemStack> stacks = new LinkedHashMap<>();
        stacks.put("remote", FACTORY.remoteHead(heads().get(0), 1));
        stacks.put("remote-tagged", FACTORY.remoteHead(heads().get(5), 64));
        stacks.put("player-name", FACTORY.playerHead(PLAYER_NAME, 3));
        stacks.put("player-uuid", FACTORY.playerHead(PLAYER_UUID, 1));
        return stacks;
    }

    static String text(ServerLevel level, ItemStack stack) {
        return stack.isEmpty() ? "-" : ItemStack.CODEC.encodeStart(
            level.registryAccess().createSerializationContext(NbtOps.INSTANCE), stack).getOrThrow().toString();
    }

    /** What the menu shows, slot by slot: the catalog, its second page, a search, a search without a match, no permission. */
    static List<String> menus(ServerLevel level, ServerPlayer player) {
        List<String> lines = new ArrayList<>();
        HeadDbDatabaseService database = database();
        HeadDbGuiService staff = gui(database, viewer -> true, (viewer, head) -> { });
        staff.openDefault(player);
        lines.addAll(slots("catalog", level, player.containerMenu));
        click(player, HeadDbGuiService.SLOT_NEXT);
        lines.addAll(slots("page 2", level, player.containerMenu));
        click(player, HeadDbGuiService.SLOT_PREVIOUS);
        lines.addAll(slots("back on page 1", level, player.containerMenu));
        staff.openSearch(player, "şövalye");
        lines.addAll(slots("search", level, player.containerMenu));
        click(player, HeadDbGuiService.SLOT_BACK);
        lines.addAll(slots("all heads again", level, player.containerMenu));
        staff.openSearch(player, "zzz");
        lines.addAll(slots("no match", level, player.containerMenu));
        gui(database, viewer -> false, (viewer, head) -> { }).openDefault(player);
        lines.addAll(slots("without permission", level, player.containerMenu));
        player.closeContainer();
        database.close();
        return lines;
    }

    static HeadDbGuiService gui(HeadDbDatabaseService database, Predicate<ServerPlayer> mayReceive, BiConsumer<ServerPlayer, Head> grant) {
        return new HeadDbGuiService(database, FACTORY, mayReceive, grant);
    }

    static void click(ServerPlayer player, int slot) {
        player.containerMenu.clicked(slot, 0, ContainerInput.PICKUP, player);
    }

    /**
     * What the placed heads and the chest hold, and what breaking a head gives back. Head i stands at
     * {@code FIRST.offset(3 * i, 0, 0)}, the same head on a wall at {@code offset(3 * i, 0, 3)}, the chest at (0, 0, 6).
     */
    static List<String> placed(ServerLevel level) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < stacks().size(); i++) {
            for (int row = 0; row <= 3; row += 3) {
                BlockPos pos = FIRST.offset(3 * i, 0, row);
                BlockState state = level.getBlockState(pos);
                ResolvableProfile owner = level.getBlockEntity(pos) instanceof SkullBlockEntity skull ? skull.getOwnerProfile() : null;
                lines.add(BlockStateParser.serialize(state));
                lines.add("  owner " + (owner == null ? "-" : ResolvableProfile.CODEC.encodeStart(NbtOps.INSTANCE, owner).getOrThrow()));
                for (ItemStack drop : Block.getDrops(state, level, pos, level.getBlockEntity(pos), null, ItemStack.EMPTY)) {
                    lines.add("  drops " + text(level, drop));
                }
            }
        }
        BlockPos chest = FIRST.offset(0, 0, 6);
        lines.add(BlockStateParser.serialize(level.getBlockState(chest)));
        if (level.getBlockEntity(chest) instanceof Container container) {
            for (int slot = 0; slot < container.getContainerSize(); slot++) {
                lines.add("  " + slot + " " + text(level, container.getItem(slot)));
            }
        }
        return lines;
    }

    private static List<String> slots(String title, ServerLevel level, AbstractContainerMenu menu) {
        List<String> lines = new ArrayList<>();
        lines.add("# " + title + ": " + menu.getClass().getSimpleName());
        for (int slot = 0; slot < HeadDbGuiService.MENU_SIZE && slot < menu.slots.size(); slot++) {
            lines.add(slot + " " + text(level, menu.getSlot(slot).getItem()));
        }
        return lines;
    }
}
