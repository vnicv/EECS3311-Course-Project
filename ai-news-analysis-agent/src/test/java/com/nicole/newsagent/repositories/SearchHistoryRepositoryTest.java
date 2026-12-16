package com.nicole.newsagent.repositories;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SearchHistoryRepositoryTest {

    @Test
    void savesQueriesInOrder() {
        SearchHistoryRepository repository = new SearchHistoryRepository();

        repository.save("technology");
        repository.save("climate policy");

        assertEquals(
                List.of("technology", "climate policy"),
                repository.findAll()
        );
    }

    @Test
    void ignoresNullAndBlankQueries() {
        SearchHistoryRepository repository = new SearchHistoryRepository();

        repository.save(null);
        repository.save("");
        repository.save("   ");

        assertTrue(repository.findAll().isEmpty());
    }

    @Test
    void suppressesOnlyConsecutiveDuplicateQueries() {
        SearchHistoryRepository repository = new SearchHistoryRepository();

        repository.save("technology");
        repository.save("technology");
        repository.save("climate");
        repository.save("technology");

        assertEquals(
                List.of("technology", "climate", "technology"),
                repository.findAll()
        );
    }

    @Test
    void clearRemovesAllQueries() {
        SearchHistoryRepository repository = new SearchHistoryRepository();
        repository.save("technology");

        repository.clear();

        assertTrue(repository.findAll().isEmpty());
    }

    @Test
    void findAllReturnsSnapshotRatherThanInternalList() {
        SearchHistoryRepository repository = new SearchHistoryRepository();
        repository.save("technology");

        List<String> result = repository.findAll();
        result.clear();

        assertEquals(List.of("technology"), repository.findAll());
    }
}
