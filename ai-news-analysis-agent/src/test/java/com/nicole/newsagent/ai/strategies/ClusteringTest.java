package com.nicole.newsagent.ai.strategies;

import com.nicole.newsagent.models.Article;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ClusteringTest {

    private Article article(
            String id,
            String title,
            String content,
            String url
    ) {
        return new Article(
                id,
                title,
                content,
                url,
                LocalDateTime.of(2026, 1, 1, 12, 0)
        );
    }

    @Test
    void emptyInputReturnsNoClusters() {
        assertTrue(new Clustering().analyze(List.of()).isEmpty());
    }

    @Test
    void oneArticleProducesOneSingleArticleCluster() {
        Article article = article(
                "a1",
                "Council approves housing plan",
                "The council approved a new housing plan after a public vote.",
                "https://news.example.com/a1"
        );

        List<List<Article>> clusters =
                new Clustering().analyze(List.of(article));

        assertEquals(1, clusters.size());
        assertEquals(List.of(article), clusters.get(0));
    }

    @Test
    void similarStoriesAreGroupedTogether() {
        Article first = article(
                "a1",
                "City council approves new housing plan",
                "The city council approved a housing plan after a public vote.",
                "https://news.example.com/a1"
        );
        Article second = article(
                "a2",
                "City council approves housing plan",
                "The council approved the city housing plan following a public vote.",
                "https://another.example.com/a2"
        );

        List<List<Article>> clusters =
                new Clustering().analyze(List.of(first, second));

        assertEquals(1, clusters.size());
        assertEquals(2, clusters.get(0).size());
        assertTrue(clusters.get(0).contains(first));
        assertTrue(clusters.get(0).contains(second));
    }

    @Test
    void unrelatedStoriesRemainInSeparateClusters() {
        Article marine = article(
                "a1",
                "Marine biologists discover rare ocean species",
                "Researchers found a rare species near the ocean floor.",
                "https://science.example.com/a1"
        );
        Article finance = article(
                "a2",
                "Central bank changes interest rates",
                "The central bank changed rates after new inflation data.",
                "https://finance.example.com/a2"
        );

        List<List<Article>> clusters =
                new Clustering().analyze(List.of(marine, finance));

        assertEquals(2, clusters.size());
        assertTrue(clusters.stream().anyMatch(c -> c.contains(marine)));
        assertTrue(clusters.stream().anyMatch(c -> c.contains(finance)));
    }
}
