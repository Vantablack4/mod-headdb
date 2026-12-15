package com.vantablack4.headdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.silentdevelopment.headdb.core.database.DatabaseSnapshot;
import io.github.silentdevelopment.headdb.core.database.DefaultHeadDatabase;
import io.github.silentdevelopment.headdb.core.database.revocation.RevocationSet;
import io.github.silentdevelopment.headdb.database.DatabaseSource;
import io.github.silentdevelopment.headdb.model.Head;
import io.github.silentdevelopment.headdb.model.HeadCategory;
import io.github.silentdevelopment.headdb.model.HeadId;
import io.github.silentdevelopment.headdb.model.HeadTag;
import io.github.silentdevelopment.headdb.model.HeadTexture;
import org.junit.jupiter.api.Test;

final class HeadCatalogTests {
    private static DefaultHeadDatabase database() {
        return new DefaultHeadDatabase(new DatabaseSnapshot("heads-database", "full", DatabaseSource.REMOTE, Instant.EPOCH, List.of(
            new Head(HeadId.remote(12), "Cat Icon", new HeadTexture("c3"), "icons", Set.of(), Set.of()),
            new Head(HeadId.remote(3), "Cute Cat", new HeadTexture("a1"), "animals", Set.of("pet", "cute"), Set.of()),
            new Head(HeadId.remote(7), "Dragon", new HeadTexture("b2"), "animals", Set.of(), Set.of())),
            List.of(new HeadCategory("animals", "Animals", ""), new HeadCategory("icons", "Icons", "")),
            List.of(new HeadTag("pet", "Pet", ""), new HeadTag("cute", "Cute", "")), List.of(), RevocationSet.empty()));
    }

    @Test
    void readsThePageAskedForInPlainTypes() {
        Map<String, Object> page = HeadCatalog.search(database(), "", "", 0, 2);

        assertThat(page.get("total")).isEqualTo(3);
        assertThat((List<?>) page.get("heads")).first()
            .isEqualTo(Map.of("id", "3", "name", "Cute Cat", "category", "animals", "texture", "a1", "tags", List.of("cute", "pet")));
        assertThat((List<?>) HeadCatalog.search(database(), "", "", 2, 2).get("heads")).hasSize(1);
    }

    @Test
    void narrowsByTextAndCategoryTogether() {
        assertThat(HeadCatalog.search(database(), "cat", "", 0, 10).get("total")).isEqualTo(2);
        assertThat(HeadCatalog.search(database(), "cat", "animals", 0, 10).get("total")).isEqualTo(1);
    }

    @Test
    void staysReadyWhileTheCatalogueIsDownloadedAgain() {
        DefaultHeadDatabase heads = new DefaultHeadDatabase();
        assertThat(HeadCatalog.state(heads)).isEqualTo("loading");
        heads.markFailed("no network");
        assertThat(HeadCatalog.state(heads)).isEqualTo("failed");

        DefaultHeadDatabase loaded = database();
        loaded.markLoading(DatabaseSource.REMOTE);
        assertThat(HeadCatalog.state(loaded)).isEqualTo("ready");
    }
}
