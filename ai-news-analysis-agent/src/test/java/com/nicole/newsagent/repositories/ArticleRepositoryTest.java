package com.nicole.newsagent.repositories;

import com.nicole.newsagent.models.Article;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ArticleRepositoryTest {

    private Article article(String id) {
        return new Article(
                id,
                "Example headline",
                "Example article content.",
                "https://example.com/article",
                LocalDateTime.of(2026, 1, 1, 12, 0)
        );
    }

    @Test
    void emptyRepositoryReturnsEmptyList() {
        ArticleRepository repository = new ArticleRepository();

        assertTrue(repository.findAll().isEmpty());
        assertNull(repository.findById("missing"));
    }

    @Test
    void savesAndFindsArticleById() {
        ArticleRepository repository = new ArticleRepository();
        Article article = article("article-1");

        repository.save(article);

        assertSame(article, repository.findById("article-1"));
    }

    @Test
    void missingArticleIdReturnsNull() {
        ArticleRepository repository = new ArticleRepository();
        repository.save(article("article-1"));

        assertNull(repository.findById("missing"));
    }

    @Test
    void findAllReturnsSnapshotRatherThanInternalList() {
        ArticleRepository repository = new ArticleRepository();
        repository.save(article("article-1"));

        List<Article> result = repository.findAll();
        result.clear();

        assertEquals(1, repository.findAll().size());
    }
}
