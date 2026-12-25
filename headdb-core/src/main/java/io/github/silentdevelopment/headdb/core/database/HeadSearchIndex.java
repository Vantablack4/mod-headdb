package io.github.silentdevelopment.headdb.core.database;

import io.github.silentdevelopment.headdb.model.Head;
import io.github.silentdevelopment.headdb.query.HeadQuery;
import io.github.silentdevelopment.headdb.query.HeadQueryResult;
import io.github.silentdevelopment.headdb.query.HeadSort;
import io.github.silentdevelopment.headdb.query.SortDirection;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jetbrains.annotations.NotNull;

/**
 * Finds a page of a text search without reading every head: searches run on the server thread, and the catalog has more
 * than 100,000 heads. Built once per catalog on the thread that loads it, and never changed afterwards.
 * <p>
 * A head is known by its position in ID order; a set of heads is a {@link BitSet} of positions.
 */
final class HeadSearchIndex {

    private final Head[] heads;
    private final int[] byName;
    private final Grams names;
    private final Grams ids;
    private final Grams hashes;
    private final Groups categories;
    private final Groups tags;
    private final Groups collections;

    HeadSearchIndex(@NotNull List<Head> heads, @NotNull Comparator<Head> idOrder) {
        this.heads = heads.toArray(Head[]::new);
        Arrays.sort(this.heads, idOrder);

        String[] lowerNames = texts(head -> head.name().toLowerCase(Locale.ROOT));
        this.byName = new int[lowerNames.length];
        Arrays.setAll(byName, position -> position);
        IntArrays.stableSort(byName, (left, right) -> lowerNames[left].compareTo(lowerNames[right]));

        this.names = new Grams(lowerNames);
        this.ids = new Grams(texts(head -> head.id().value()));
        this.hashes = new Grams(texts(head -> head.texture().hash()));
        this.categories = new Groups(this.heads, head -> List.of(head.category()));
        this.tags = new Groups(this.heads, Head::tags);
        this.collections = new Groups(this.heads, Head::collections);
    }

    /** Whether the index has the answer: by relevance, or by ID without a text, and not narrowed down any further. */
    static boolean answers(@NotNull HeadQuery query) {
        boolean ordered = query.sort() == HeadSort.RELEVANCE
                || query.sort() == HeadSort.ID && query.direction() == SortDirection.ASCENDING && query.text().isBlank();

        return ordered && query.source() == null && query.ids().isEmpty() && query.categories().isEmpty() && query.tags().isEmpty() && query.collections().isEmpty();
    }

    @NotNull HeadQueryResult search(@NotNull HeadQuery query) {
        if (query.text().isBlank()) {
            int from = Math.min(query.offset(), heads.length);
            int to = Math.min(from + query.limit(), heads.length);
            return new HeadQueryResult(Arrays.asList(heads).subList(from, to), heads.length, query.offset(), query.limit());
        }

        Page page = find(query, true);
        return new HeadQueryResult(page.heads, page.total, query.offset(), query.limit());
    }

    /** The heads of {@link #search}, without looking for more once the page is full. */
    @NotNull List<Head> searchHeads(@NotNull HeadQuery query) {
        if (query.text().isBlank()) {
            return search(query).heads();
        }

        return List.copyOf(find(query, false).heads);
    }

    private @NotNull Page find(@NotNull HeadQuery query, boolean countAll) {
        String text = query.text().toLowerCase(Locale.ROOT);
        BitSet found = new BitSet(heads.length);
        Page page = new Page(query, countAll);
        int first = firstByName(name -> name.compareTo(text) >= 0);
        int longer = firstByName(name -> name.compareTo(text) > 0);
        int other = firstByName(name -> name.compareTo(text) > 0 && !name.startsWith(text));

        // From the best kind of match to the weakest; a head counts for the first kind it belongs to.
        List<Runnable> kinds = List.of(
                () -> addByName(first, longer, found),
                () -> addByName(longer, other, found),
                () -> names.addContaining(text, found, page.missing()),
                () -> categories.addEqual(text, found),
                () -> tags.addEqual(text, found),
                () -> collections.addEqual(text, found),
                () -> ids.addContaining(text, found, page.missing()),
                () -> hashes.addContaining(text, found, page.missing()),
                () -> {
                    categories.addContaining(text, found);
                    tags.addContaining(text, found);
                    collections.addContaining(text, found);
                }
        );

        for (Runnable kind : kinds) {
            kind.run();
            page.append(found);
            if (page.missing() <= 0) {
                break;
            }
        }
        return page;
    }

    /** The first place in name order that is {@code past} a point; every later one has to be past it too. */
    private int firstByName(@NotNull Predicate<String> past) {
        int low = 0;
        int high = byName.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (past.test(names.texts.get(byName[middle]))) {
                high = middle;
            } else {
                low = middle + 1;
            }
        }
        return low;
    }

    private void addByName(int from, int to, @NotNull BitSet found) {
        for (int index = from; index < to; index++) {
            found.set(byName[index]);
        }
    }

    private String[] texts(@NotNull Function<Head, String> text) {
        return Arrays.stream(heads).map(text).toArray(String[]::new);
    }

    /** Collects the heads of the page asked for while the kinds of matches are appended, and counts them. */
    private final class Page {

        private final List<Head> heads = new ArrayList<>();
        private final BitSet counted = new BitSet(HeadSearchIndex.this.heads.length);
        private final int offset;
        private final int limit;
        private final boolean countAll;
        private int total;

        private Page(@NotNull HeadQuery query, boolean countAll) {
            this.offset = query.offset();
            this.limit = query.limit();
            this.countAll = countAll;
        }

        /** How many more heads it takes until the rest does not matter. */
        private long missing() {
            return countAll ? Long.MAX_VALUE : (long) offset + limit - total;
        }

        /** Appends what is new in {@code found}, in ID order. */
        private void append(@NotNull BitSet found) {
            BitSet added = (BitSet) found.clone();
            added.andNot(counted);
            counted.or(added);

            int rank = total;
            total += added.cardinality();
            if (total <= offset) {
                return;
            }

            for (int position = added.nextSetBit(0); position >= 0 && heads.size() < limit; position = added.nextSetBit(position + 1)) {
                if (rank++ >= offset) {
                    heads.add(HeadSearchIndex.this.heads[position]);
                }
            }
        }
    }

    /** Many short texts in one piece of memory: reading them object by object is what makes going through them slow. */
    private static final class Texts {

        private final String all;
        private final int[] ends;

        private Texts(String[] texts) {
            this.all = String.join("", texts);
            this.ends = new int[texts.length];
            int end = 0;
            for (int index = 0; index < texts.length; index++) {
                end += texts[index].length();
                ends[index] = end;
            }
        }

        private int start(int index) {
            return index == 0 ? 0 : ends[index - 1];
        }

        private @NotNull String get(int index) {
            return all.substring(start(index), ends[index]);
        }

        private boolean contains(int index, @NotNull String part) {
            return all.indexOf(part, start(index), ends[index]) >= 0;
        }
    }

    /** A set of heads that is filled in ID order: a list while that is smaller than one bit for every head. */
    private static final class Positions {

        private final int heads;
        private IntArrayList list = new IntArrayList();
        private BitSet bits;

        private Positions(int heads) {
            this.heads = heads;
        }

        private void add(int position) {
            if (bits != null) {
                bits.set(position);
                return;
            }

            if (list.isEmpty() || list.getInt(list.size() - 1) != position) {
                list.add(position);
            }

            if (list.size() > heads / Integer.SIZE) {
                bits = bits();
                list = null;
            }
        }

        private void trim() {
            if (list != null) {
                list.trim();
            }
        }

        private void addTo(@NotNull BitSet found) {
            if (bits != null) {
                found.or(bits);
            } else {
                list.forEach(found::set);
            }
        }

        private @NotNull BitSet bits() {
            if (bits != null) {
                return bits;
            }

            BitSet result = new BitSet(heads);
            addTo(result);
            return result;
        }
    }

    /** One text of every head, and which heads have a character, or two next to each other, anywhere in it. */
    private static final class Grams {

        private final Texts texts;
        private final Long2ObjectOpenHashMap<Positions> heads = new Long2ObjectOpenHashMap<>();

        private Grams(String[] texts) {
            this.texts = new Texts(texts);

            for (int position = 0; position < texts.length; position++) {
                String text = texts[position];
                for (int index = 0; index < text.length(); index++) {
                    add(single(text, index), position);
                    if (index > 0) {
                        add(pair(text, index), position);
                    }
                }
            }
            heads.values().forEach(Positions::trim);
        }

        private void add(long gram, int position) {
            Positions positions = heads.get(gram);
            if (positions == null) {
                positions = new Positions(texts.ends.length);
                heads.put(gram, positions);
            }
            positions.add(position);
        }

        /** Adds the heads with {@code part} in their text, the first {@code enough} in ID order at least. */
        private void addContaining(@NotNull String part, @NotNull BitSet found, long enough) {
            if (part.length() <= 2) {
                Positions exact = heads.get(part.length() == 1 ? single(part, 0) : pair(part, 1));
                if (exact != null) {
                    exact.addTo(found);
                }
                return;
            }

            // Only a head that has every pair of the text can have the text.
            BitSet candidates = null;
            for (int index = 1; index < part.length(); index++) {
                Positions pair = heads.get(pair(part, index));
                if (pair == null) {
                    return;
                }

                if (candidates == null) {
                    candidates = (BitSet) pair.bits().clone();
                } else {
                    candidates.and(pair.bits());
                }
                if (candidates.isEmpty()) {
                    return;
                }
            }

            candidates.andNot(found);
            long missing = enough;
            for (int position = candidates.nextSetBit(0); position >= 0 && missing > 0; position = candidates.nextSetBit(position + 1)) {
                if (texts.contains(position, part)) {
                    found.set(position);
                    missing--;
                }
            }
        }

        private static long single(@NotNull String text, int index) {
            return text.charAt(index);
        }

        private static long pair(@NotNull String text, int index) {
            return (text.charAt(index - 1) + 1L) << 16 | text.charAt(index);
        }
    }

    /** The heads of every category, tag or collection. */
    private static final class Groups {

        private final Map<String, Positions> heads = new HashMap<>();
        private final Texts ids;
        private final Positions[] byId;

        private Groups(Head[] heads, @NotNull Function<Head, Collection<String>> ids) {
            for (int position = 0; position < heads.length; position++) {
                for (String id : ids.apply(heads[position])) {
                    this.heads.computeIfAbsent(id, key -> new Positions(heads.length)).add(position);
                }
            }
            this.heads.values().forEach(Positions::trim);
            this.ids = new Texts(this.heads.keySet().toArray(String[]::new));
            this.byId = this.heads.values().toArray(Positions[]::new);
        }

        private void addEqual(@NotNull String id, @NotNull BitSet found) {
            Positions positions = heads.get(id);
            if (positions != null) {
                positions.addTo(found);
            }
        }

        private void addContaining(@NotNull String part, @NotNull BitSet found) {
            for (int index = 0; index < byId.length; index++) {
                if (ids.contains(index, part)) {
                    byId[index].addTo(found);
                }
            }
        }
    }
}
