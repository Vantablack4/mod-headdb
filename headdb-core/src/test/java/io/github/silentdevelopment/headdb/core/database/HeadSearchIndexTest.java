package io.github.silentdevelopment.headdb.core.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import io.github.silentdevelopment.headdb.core.database.revocation.RevocationSet;
import io.github.silentdevelopment.headdb.database.DatabaseSource;
import io.github.silentdevelopment.headdb.model.Head;
import io.github.silentdevelopment.headdb.model.HeadCategory;
import io.github.silentdevelopment.headdb.model.HeadCollection;
import io.github.silentdevelopment.headdb.model.HeadId;
import io.github.silentdevelopment.headdb.model.HeadSource;
import io.github.silentdevelopment.headdb.model.HeadTag;
import io.github.silentdevelopment.headdb.model.HeadTexture;
import io.github.silentdevelopment.headdb.query.HeadQuery;
import io.github.silentdevelopment.headdb.query.HeadQueryResult;
import io.github.silentdevelopment.headdb.query.HeadSort;
import io.github.silentdevelopment.headdb.query.SortDirection;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The index against a search that reads every head: same heads, same order, same total. */
final class HeadSearchIndexTest {

    private static final List<String> NAMES = List.of("Lantern", "lantern", "Red Lantern", "Şövalye Miğferi", "İstanbul Işığı", "IĞDIR KİLİMİ", "ıssız ada", "Çöğür",
            "ΟΔΟΣ", "Straße", "\uD83D\uDC31 Kedi", "l", "L", "11", "Cafe\u0301", "Animals", "cute", "a\u0000b", "日本 語");
    private static final List<String> CATEGORIES = List.of("animals", "food-and-drinks", "l");
    private static final List<String> TAGS = List.of("cute", "lantern", "hair-brown", "şövalye");
    private static final List<String> COLLECTIONS = List.of("christmas", "red");
    private static final String LETTERS = "aelnrıiİIşŞğĞöÖσςΣß012f -:\u0307\uD83D\uDC31";

    @Test
    void findsTheSamePagesAsReadingEveryHead() {
        for (int heads : new int[] {0, 1, 2, 63, 64, 65, 300, 700}) {
            Random random = new Random(heads);
            DatabaseSnapshot snapshot = snapshot(heads(heads, random));
            DefaultHeadDatabase database = new DefaultHeadDatabase(snapshot);

            for (int search = 0; search < 500; search++) {
                HeadQuery query = query(snapshot, random);
                HeadQueryResult result = database.search(query);
                List<Head> expected = readEveryHead(snapshot, query.text().toLowerCase(Locale.ROOT));

                int from = Math.min(query.offset(), expected.size());
                int to = Math.min(from + query.limit(), expected.size());
                assertEquals(new HeadQueryResult(expected.subList(from, to), expected.size(), query.offset(), query.limit()), result, () -> heads + " heads, " + query);
                assertEquals(result.heads(), database.searchHeads(query), () -> heads + " heads, " + query);
            }
        }
    }

    @Test
    void searchDoesNotGoThroughTheWholeCatalog() {
        DefaultHeadDatabase database = new DefaultHeadDatabase(snapshot(heads(20_000, new Random(1))));
        ThreadMXBean thread = (ThreadMXBean) ManagementFactory.getThreadMXBean();

        for (HeadQuery query : List.of(page("", 5000), page("l", 0), page("lantern", 28), page("12", 0))) {
            assertTrue(database.search(query).total() > 1000);

            long before = thread.getCurrentThreadAllocatedBytes();
            database.search(query);
            long allocated = thread.getCurrentThreadAllocatedBytes() - before;

            // Filtering and sorting 20,000 heads takes several megabytes.
            assertTrue(allocated < 512 * 1024, () -> "\"" + query.text() + "\" allocated " + allocated + " bytes");
        }
    }

    @Test
    void searchesTheReplacementAfterAReload() {
        DefaultHeadDatabase database = new DefaultHeadDatabase(snapshot(heads(300, new Random(1))));
        DatabaseSnapshot replacement = snapshot(heads(20, new Random(2)));

        database.replace(replacement);

        assertEquals(readEveryHead(replacement, ""), database.search(page("", 0)).heads());
        assertEquals(readEveryHead(replacement, "l").size(), database.search(page("l", 0)).total());
        assertEquals(20, database.search(page("", 5000)).total());
    }

    /** The way every search went before there was an index. */
    private static List<Head> readEveryHead(DatabaseSnapshot snapshot, String text) {
        Comparator<Head> byId = Comparator.comparing((Head head) -> head.id().source()).thenComparing(HeadSearchIndexTest::number).thenComparing(head -> number(head) == Long.MAX_VALUE ? head.id().key() : "");
        if (text.isBlank()) {
            return snapshot.heads().stream().sorted(byId).toList();
        }

        return snapshot.heads().stream().filter(head -> score(head, text) >= 0).sorted(Comparator.comparing((Head head) -> -score(head, text)).thenComparing(byId)).toList();
    }

    private static long number(Head head) {
        return head.id().source() == HeadSource.REMOTE ? Long.parseLong(head.id().key()) : Long.MAX_VALUE;
    }

    private static int score(Head head, String text) {
        String name = head.name().toLowerCase(Locale.ROOT);
        if (name.contains(text)) {
            return name.equals(text) ? 100 : name.startsWith(text) ? 75 : 50;
        }
        if (head.category().equals(text)) {
            return 40;
        }
        if (head.tags().contains(text)) {
            return 35;
        }
        if (head.collections().contains(text)) {
            return 30;
        }
        if (head.id().value().contains(text)) {
            return 20;
        }
        if (head.texture().hash().contains(text)) {
            return 10;
        }
        return Stream.of(Set.of(head.category()), head.tags(), head.collections()).flatMap(Set::stream).anyMatch(id -> id.contains(text)) ? 0 : -1;
    }

    private static HeadQuery page(String text, int offset) {
        return HeadQuery.builder().text(text).sort(text.isBlank() ? HeadSort.ID : HeadSort.RELEVANCE).offset(offset).limit(28).build();
    }

    private static HeadQuery query(DatabaseSnapshot snapshot, Random random) {
        String text = text(snapshot, random);
        text = switch (random.nextInt(5)) {
            case 0 -> text.toUpperCase(Locale.ROOT);
            case 1 -> text.toUpperCase(Locale.forLanguageTag("tr"));
            case 2 -> " " + text + "\t";
            default -> text;
        };
        SortDirection direction = random.nextBoolean() ? SortDirection.ASCENDING : SortDirection.DESCENDING;
        boolean byId = text.isBlank() && direction == SortDirection.ASCENDING;
        return HeadQuery.builder().text(text).sort(byId ? HeadSort.ID : HeadSort.RELEVANCE).direction(direction).offset(random.nextInt(3) * random.nextInt(60)).limit(1 + random.nextInt(60)).build();
    }

    private static String text(DatabaseSnapshot snapshot, Random random) {
        int kind = snapshot.heads().isEmpty() ? 3 + random.nextInt(3) : random.nextInt(6);
        return switch (kind) {
            case 0 -> part(any(snapshot.heads(), random).name(), random);
            case 1 -> part(any(snapshot.heads(), random).id().value(), random);
            case 2 -> part(any(snapshot.heads(), random).texture().hash(), random);
            case 3 -> any(NAMES, random);
            case 4 -> part(any(any(List.of(CATEGORIES, TAGS, COLLECTIONS), random), random), random);
            default -> {
                StringBuilder letters = new StringBuilder();
                for (int length = random.nextInt(4); length > 0; length--) {
                    letters.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
                }
                yield letters.toString();
            }
        };
    }

    private static String part(String text, Random random) {
        if (random.nextInt(4) == 0) {
            return text;
        }

        int from = random.nextInt(text.length());
        return text.substring(from, Math.min(text.length(), from + 1 + random.nextInt(6)));
    }

    private static List<Head> heads(int count, Random random) {
        List<Head> heads = new ArrayList<>();
        Set<HeadId> ids = new HashSet<>();
        while (heads.size() < count) {
            HeadId id = switch (random.nextInt(12)) {
                case 0 -> HeadId.custom("özel-" + random.nextInt(9999));
                case 1 -> HeadId.player(new UUID(random.nextLong(), random.nextLong()));
                case 2 -> HeadId.remote("00" + (1 + random.nextInt(count)));
                default -> HeadId.remote(1 + random.nextInt(count * 2));
            };
            if (!ids.add(id)) {
                continue;
            }

            String name = any(NAMES, random) + (random.nextBoolean() ? "" : " " + random.nextInt(30));
            String hash = Long.toHexString(random.nextLong()) + Long.toHexString(random.nextLong());
            heads.add(new Head(id, name, new HeadTexture(hash), any(CATEGORIES, random), some(TAGS, random), some(COLLECTIONS, random)));
        }

        Collections.shuffle(heads, random);
        return heads;
    }

    private static Set<String> some(List<String> values, Random random) {
        return Set.copyOf(values.subList(0, random.nextInt(values.size() + 1)));
    }

    private static <T> T any(List<T> values, Random random) {
        return values.get(random.nextInt(values.size()));
    }

    private static DatabaseSnapshot snapshot(List<Head> heads) {
        return new DatabaseSnapshot("heads-database", "full", DatabaseSource.REMOTE, Instant.EPOCH, heads,
                CATEGORIES.stream().map(id -> new HeadCategory(id, id, "")).toList(),
                TAGS.stream().map(id -> new HeadTag(id, id, "")).toList(),
                COLLECTIONS.stream().map(id -> new HeadCollection(id, id, "")).toList(),
                RevocationSet.empty());
    }
}
