package com.nicole.newsagent.agent;

import com.nicole.newsagent.ai.LLMClient;
import com.nicole.newsagent.models.Article;
import com.nicole.newsagent.models.Topic;
import com.nicole.newsagent.repositories.ArticleRepository;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class NewsAnalysisAgentTopicIntegrationTest {

    @Test
    void createTrackListAndUntrackTopicFlow() {
        NewsAnalysisAgent agent =
                new NewsAnalysisAgent(new LLMClient(), new ArticleRepository());

        Topic topic = agent.createTopic("Renewable Energy");
        agent.trackTopic(topic.getName());

        assertEquals(1, agent.getAllTopics().size());
        assertEquals("Renewable Energy", agent.getAllTopics().get(0).getName());
        assertEquals(List.of("Renewable Energy"), agent.getTrackedTopics());

        agent.untrackTopic("Renewable Energy");

        assertTrue(agent.getTrackedTopics().isEmpty());
        assertEquals(1, agent.getAllTopics().size());
    }

    @Test
    void creatingSameTopicWithDifferentCaseReturnsExistingTopic() {
        NewsAnalysisAgent agent =
                new NewsAnalysisAgent(new LLMClient(), new ArticleRepository());

        Topic first = agent.createTopic("Climate Policy");
        Topic second = agent.createTopic("climate policy");

        assertSame(first, second);
        assertEquals(1, agent.getAllTopics().size());
    }

    @Test
    void briefingUsesStoredArticlesAndReturnsEmptyStateMessage() {
        ArticleRepository articles = new ArticleRepository();
        NewsAnalysisAgent agent =
                new NewsAnalysisAgent(new LLMClient(), articles);

        assertEquals(
                "No articles available. Fetch some news first.",
                agent.generateDailyBriefing()
        );

        Article article = new Article(
                "article-1",
                "Housing plan approved",
                "The city council approved a new housing plan after a public vote. "
                        + "The project will add homes over the next five years.",
                "https://news.example.com/housing",
                LocalDateTime.of(2026, 1, 1, 12, 0)
        );
        articles.save(article);

        String briefing = agent.generateDailyBriefing();

        assertTrue(briefing.contains("Generated from 1 articles across 1 story clusters."));
        assertTrue(briefing.contains("Headline: Housing plan approved"));
        assertTrue(briefing.contains("The city council approved a new housing plan"));
    }
}
