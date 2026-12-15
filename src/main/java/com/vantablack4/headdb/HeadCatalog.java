package com.vantablack4.headdb;

import java.util.List;
import java.util.Map;

import io.github.silentdevelopment.headdb.database.DatabaseState;
import io.github.silentdevelopment.headdb.database.HeadDatabase;
import io.github.silentdevelopment.headdb.model.Head;
import io.github.silentdevelopment.headdb.query.HeadQuery;
import io.github.silentdevelopment.headdb.query.HeadQueryResult;
import io.github.silentdevelopment.headdb.query.HeadSort;
import io.github.silentdevelopment.headdb.query.SortDirection;
import net.minecraft.server.level.ServerPlayer;

/**
 * The head catalogue for other mods: plain Java types only, because mod-admin-tools calls it by reflection. Reading is
 * safe on any thread (a search walks the whole catalogue, so better not on the server's); {@link #give} is for the
 * server thread.
 */
public final class HeadCatalog {
    private static volatile HeadDatabase database;
    private static volatile HeadDbCommands commands;

    private HeadCatalog() {
    }

    static void use(HeadDatabase heads, HeadDbCommands giver) {
        commands = giver;
        database = heads;
    }

    /** {@code ready}, {@code loading} or {@code failed}. A catalogue being downloaded again stays ready with the old one. */
    public static String state() {
        return database == null ? "loading" : state(database);
    }

    static String state(HeadDatabase heads) {
        if (heads.stats().heads() > 0) {
            return "ready";
        }
        return heads.status().state() == DatabaseState.FAILED ? "failed" : "loading";
    }

    /** {@code id -> English name} of every category, as {@code [id, name]} pairs in the catalogue's order. */
    public static List<String[]> categories() {
        return database == null ? List.of()
            : database.categories().stream().map(each -> new String[] {each.id(), each.name()}).toList();
    }

    /**
     * The heads that match: {@code total}, and from {@code offset} on at most {@code limit} of them in {@code heads}, each
     * with {@code id}, {@code name}, {@code category}, {@code texture} (the skin's hash) and {@code tags}. An empty text or
     * category asks for all.
     */
    public static Map<String, Object> search(String text, String category, int offset, int limit) {
        return database == null ? Map.of("total", 0, "heads", List.of()) : search(database, text, category, offset, limit);
    }

    static Map<String, Object> search(HeadDatabase heads, String text, String category, int offset, int limit) {
        boolean all = text.isBlank();
        HeadQuery.Builder query = HeadQuery.builder()
            .text(text)
            .sort(all ? HeadSort.ID : HeadSort.RELEVANCE)
            .direction(all ? SortDirection.ASCENDING : SortDirection.DESCENDING)
            .offset(offset)
            .limit(limit);
        if (!category.isBlank()) {
            query.category(category);
        }
        HeadQueryResult found = heads.search(query.build());
        return Map.of("total", found.total(), "heads", found.heads().stream().map(HeadCatalog::plain).toList());
    }

    private static Map<String, Object> plain(Head head) {
        return Map.of("id", head.id().display(), "name", head.name(), "category", head.category(),
            "texture", head.texture().hash(), "tags", head.tags().stream().sorted().toList());
    }

    /**
     * Gives {@code player} the head, with {@code /agivehead}'s permission check: {@code ok}, then {@code name}, or the
     * {@code message} why not.
     */
    public static Map<String, Object> give(ServerPlayer player, String id, int amount) {
        HeadDbCommands giver = commands;
        return giver == null ? Map.of("ok", false, "message", "Kafa kataloğu hazır değil.") : giver.giveSelf(player, id, amount);
    }
}
