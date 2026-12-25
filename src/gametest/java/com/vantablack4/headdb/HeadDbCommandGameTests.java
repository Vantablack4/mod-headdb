package com.vantablack4.headdb;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.Suggestion;
import com.vantablack4.characters.ActiveCharacterRegistry;
import com.vantablack4.characters.VantablackCharacterServices;
import com.vantablack4.characters.api.CharacterSummary;
import com.vantablack4.gateway.session.VerifiedMinecraftSession;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.permission.v1.PermissionContext;
import net.fabricmc.fabric.api.permission.v1.PermissionEvents;
import net.fabricmc.fabric.api.permission.v1.PermissionNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.ParseBox;
import net.minecraft.commands.ParseContext;
import net.minecraft.commands.ServerPlayerSuggestionContext;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** The commands and the menu in the hands of staff, against the small database of {@link TestHeads}. */
public final class HeadDbCommandGameTests {
    /** Which nodes a test player has; LuckPerms answers this on the real server. */
    private static final Map<UUID, Set<PermissionNode<?>>> GRANTED = new ConcurrentHashMap<>();
    private static final FabricHeadItemFactory FACTORY = new FabricHeadItemFactory();

    static {
        PermissionEvents.ON_REQUEST.register(new PermissionEvents.OnRequest() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> T handlePermissionRequest(PermissionContext context, PermissionNode<T> permission) {
                Set<PermissionNode<?>> granted = GRANTED.get(context.uuid());
                return granted != null && granted.contains(permission) ? (T) Boolean.TRUE : null;
            }
        });
    }

    /** The commands of the running mod are there, and only for those who hold the node. */
    @GameTest
    public void theServerOffersTheCommandsToStaffOnly(GameTestHelper helper) {
        ServerPlayer player = player(helper, "Yetki Deneyen");
        List<String> staff = List.of("agivehead", "agiveplayerhead", "arefreshheaddb", "averifyheaddb", "aheaddbstatus");
        for (String open : List.of("hdb", "headdb")) {
            helper.assertTrue(serverOffers(player, open), "/" + open + " is for everyone");
        }
        for (String name : staff) {
            helper.assertFalse(serverOffers(player, name), "/" + name + " without its node");
        }
        GRANTED.put(player.getUUID(), Set.of(HeadDbCommands.GIVE_REMOTE_PERMISSION));
        for (String name : staff) {
            helper.assertValueEqual(serverOffers(player, name), name.equals("agivehead"), "/" + name + " with only the give node");
        }
        leave(helper, player);
        helper.succeed();
    }

    @GameTest
    public void staffGiveHeadsByCharacterName(GameTestHelper helper) {
        ServerPlayer staff = staff(helper, "Baş Yetkili");
        ServerPlayer target = player(helper, "Mira Közdemir");
        Tree commands = new Tree();

        helper.assertValueEqual(commands.run(staff, "agivehead 6 \"mira közdemir\" 5"), 1, "give by name");
        helper.assertTrue(ItemStack.matches(target.getInventory().getItem(0), FACTORY.remoteHead(TestHeads.heads().get(5), 5)),
            "received " + TestHeads.text(helper.getLevel(), target.getInventory().getItem(0)));
        helper.assertValueEqual(commands.run(staff, "agivehead 6 \"Mira Közdemir\" 60 ödül"), 1, "give more");
        helper.assertValueEqual(target.getInventory().getItem(0).getCount(), 64, "the same heads pile up");
        helper.assertValueEqual(target.getInventory().getItem(1).getCount(), 1, "and the rest lies beside them");
        helper.assertValueEqual(commands.run(staff, "agiveplayerhead Notch self 2"), 1, "player head");
        helper.assertTrue(ItemStack.matches(staff.getInventory().getItem(0), FACTORY.playerHead("Notch", 2)),
            "received " + TestHeads.text(helper.getLevel(), staff.getInventory().getItem(0)));
        helper.assertValueEqual(commands.run(staff, "agivehead 99 self 1"), 0, "unknown head");
        helper.assertValueEqual(commands.run(staff, "agivehead 1 Kimse 1"), 0, "unknown target");
        commands.close();
        leave(helper, staff, target);
        helper.succeed();
    }

    /** The network code refuses a player name over 16 characters and throws out whoever is sent such a head. */
    @GameTest
    public void aPlayerHeadWithATooLongNameIsNotGiven(GameTestHelper helper) {
        ServerPlayer staff = staff(helper, "Uzun Adlı");
        Tree commands = new Tree();
        commands.run(staff, "agiveplayerhead 069a79f444e94726a5befca90e38aaf5 self 1");
        helper.assertTrue(staff.getInventory().isEmpty(), "received " + staff.getInventory().getItem(0));
        helper.assertValueEqual(commands.run(staff, "agiveplayerhead abcdefghijklmnop self 1"), 1, "a name of 16 characters");
        commands.close();
        leave(helper, staff);
        helper.succeed();
    }

    /** A full inventory drops the head at the player's feet once: not twice, not never. */
    @GameTest
    public void aFullInventoryDropsTheHead(GameTestHelper helper) {
        ServerPlayer staff = staff(helper, "Dolu Çanta");
        var at = helper.absoluteVec(new Vec3(1.5, 1, 1.5));
        staff.snapTo(at.x, at.y, at.z, 0, 0);
        staff.getAbilities().instabuild = false; // a full creative inventory swallows what it is given
        for (int slot = 0; slot < staff.getInventory().getContainerSize(); slot++) {
            staff.getInventory().setItem(slot, new ItemStack(Items.STONE, 64));
        }
        Tree commands = new Tree();
        helper.assertValueEqual(commands.run(staff, "agivehead 1 self 3"), 1, "give");
        commands.close();
        List<ItemStack> dropped = helper.getLevel().getEntitiesOfClass(ItemEntity.class, staff.getBoundingBox().inflate(3)).stream()
            .map(ItemEntity::getItem).toList();
        helper.assertValueEqual(dropped.size(), 1, "dropped stacks");
        helper.assertTrue(ItemStack.matches(dropped.getFirst(), FACTORY.remoteHead(TestHeads.heads().get(0), 3)),
            "dropped " + TestHeads.text(helper.getLevel(), dropped.getFirst()));
        helper.getLevel().getEntitiesOfClass(ItemEntity.class, staff.getBoundingBox().inflate(3)).forEach(ItemEntity::discard);
        leave(helper, staff);
        helper.succeed();
    }

    /** Clicking a head in the menu gives it to staff; others see it but get nothing, and nobody can take the shown item. */
    @GameTest
    public void clickingAHeadGivesItToStaffOnly(GameTestHelper helper) {
        ServerPlayer staff = staff(helper, "Menü Yetkilisi");
        ServerPlayer visitor = player(helper, "Meraklı Oyuncu");
        Tree commands = new Tree();
        for (ServerPlayer player : List.of(staff, visitor)) {
            helper.assertValueEqual(commands.run(player, "hdb"), 1, "open the menu");
            TestHeads.click(player, HeadDbGuiService.RESULT_SLOTS[1]);
            helper.assertTrue(player.containerMenu.getCarried().isEmpty(), "the shown head is not taken along");
            helper.assertTrue(player.containerMenu.getSlot(HeadDbGuiService.RESULT_SLOTS[1]).hasItem(), "the shown head stays");
        }
        helper.assertTrue(ItemStack.matches(staff.getInventory().getItem(0), FACTORY.remoteHead(TestHeads.heads().get(1), 1)),
            "received " + TestHeads.text(helper.getLevel(), staff.getInventory().getItem(0)));
        helper.assertTrue(visitor.getInventory().isEmpty(), "a player without the node gets nothing");
        commands.close();
        leave(helper, staff, visitor);
        helper.succeed();
    }

    /** Tab offers head ids and character names, quoted where they need it. */
    @GameTest
    public void tabOffersHeadIdsAndCharacterNames(GameTestHelper helper) {
        ServerPlayer staff = staff(helper, "Öneren Yetkili");
        ServerPlayer other = player(helper, "Tekad");
        ServerPlayer noCharacter = helper.makeMockServerPlayerInLevel();
        Tree commands = new Tree();
        helper.assertValueEqual(commands.suggest(staff, "agivehead "), IntStream.rangeClosed(1, 25).mapToObj(Integer::toString).sorted().toList(),
            "the first 25 head ids");
        helper.assertValueEqual(commands.suggest(staff, "agivehead 2"), numbersStartingWith("2"), "head ids");
        helper.assertValueEqual(commands.suggest(staff, "hdb info 3"), numbersStartingWith("3"), "head ids for info");
        helper.assertValueEqual(commands.suggest(staff, "agivehead 2 s"), List.of("self"), "yourself");
        helper.assertValueEqual(commands.suggest(staff, "agivehead 2 Tek"), List.of("Tekad"), "a name");
        // mod-characters finds a character by any part of the name
        helper.assertValueEqual(commands.suggest(staff, "agivehead 2 yetk"), List.of("\"Öneren Yetkili\""), "a name by its middle");
        helper.assertValueEqual(commands.suggest(staff, "agivehead 2 \"Öneren"), List.of("\"Öneren Yetkili\""), "a name in quotes");
        helper.assertValueEqual(commands.suggest(staff, "agivehead 2 test-mock"), List.of(), "account names stay hidden");
        helper.assertValueEqual(commands.suggest(staff, "hdb give 2 se"), List.of(), "the old form has no self");
        helper.assertValueEqual(commands.suggest(other, "agivehead 2"), List.of(), "without the node");
        commands.close();
        leave(helper, staff, other, noCharacter);
        helper.succeed();
    }

    // ------------------------------------------------------------ support

    /** The mod's commands over the test database, in a tree of their own. */
    private static final class Tree implements AutoCloseable {
        private final HeadDbDatabaseService database = TestHeads.database();
        private final CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();

        Tree() {
            new HeadDbCommands(HeadDbConfig.load(), database, FACTORY).register(dispatcher);
        }

        /** Runs it the way the server does and gives back what the command returned; -1 when it never ran. */
        int run(ServerPlayer player, String command) {
            int[] result = {-1};
            CommandSourceStack source = player.createCommandSourceStack().withCallback((success, value) -> result[0] = value);
            Commands.performCommand(source, ParseBox.fromFullTree(dispatcher).parse(command, ParseContext.of(source)), command);
            return result[0];
        }

        List<String> suggest(ServerPlayer player, String typed) {
            return SuggestionBox.fromFullTree(dispatcher).parse(typed, new ServerPlayerSuggestionContext(player))
                .computeSuggestions().join().getList().stream().map(Suggestion::getText).sorted().toList();
        }

        @Override
        public void close() {
            database.close();
        }
    }

    /** Whether the running server knows the command and lets this player use it. */
    private static boolean serverOffers(ServerPlayer player, String command) {
        return !player.level().getServer().getCommands().parseBox()
            .parse(command, ParseContext.of(player.createCommandSourceStack())).isEmpty();
    }

    /** The ids Tab offers after {@code prefix}; what is already typed in full is not offered again. */
    private static List<String> numbersStartingWith(String prefix) {
        List<String> ids = new ArrayList<>();
        for (int id = 1; id <= 30; id++) {
            if (Integer.toString(id).startsWith(prefix) && !Integer.toString(id).equals(prefix)) {
                ids.add(Integer.toString(id));
            }
        }
        return ids.stream().sorted().toList();
    }

    private static ServerPlayer staff(GameTestHelper helper, String characterName) {
        ServerPlayer player = player(helper, characterName);
        GRANTED.put(player.getUUID(), Set.of(HeadDbCommands.GIVE_REMOTE_PERMISSION, HeadDbCommands.GIVE_PLAYER_PERMISSION));
        return player;
    }

    /** A mock player playing an active character of that name. */
    private static ServerPlayer player(GameTestHelper helper, String characterName) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        UUID account = UUID.randomUUID();
        ActiveCharacterRegistry characters = VantablackCharacterServices.activeCharacters().orElseThrow();
        characters.startSelection(player.getUUID(), new VerifiedMinecraftSession(account, player.getUUID(), 1, "headdb-test",
            characterName, "test", "test", "test", "test", Set.of(), Instant.now()));
        characters.activate(player.getUUID(), new CharacterSummary(UUID.randomUUID(), account, characterName, "İnsan", "human",
            "Kadın", 30, "", null, "active", null, true, null), 1);
        return player;
    }

    private static void leave(GameTestHelper helper, ServerPlayer... players) {
        for (ServerPlayer player : players) {
            GRANTED.remove(player.getUUID());
            helper.getLevel().getServer().getPlayerList().remove(player);
            VantablackCharacterServices.activeCharacters().orElseThrow().remove(player.getUUID());
        }
    }
}
