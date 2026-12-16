package com.nicole.newsagent.repositories;

import com.nicole.newsagent.models.Topic;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TopicRepositoryTest {

    @Test
    void emptyRepositoryReturnsEmptyList() {
        TopicRepository repository = new TopicRepository();

        assertTrue(repository.findAll().isEmpty());
        assertNull(repository.findById("missing"));
        assertNull(repository.findByName("missing"));
    }

    @Test
    void savesAndFindsTopicById() {
        TopicRepository repository = new TopicRepository();
        Topic topic = new Topic("topic-1", "Technology");

        repository.save(topic);

        assertSame(topic, repository.findById("topic-1"));
    }

    @Test
    void findsTopicByNameIgnoringCase() {
        TopicRepository repository = new TopicRepository();
        Topic topic = new Topic("topic-1", "Renewable Energy");
        repository.save(topic);

        assertSame(topic, repository.findByName("renewable energy"));
    }

    @Test
    void deleteReturnsWhetherTopicWasFound() {
        TopicRepository repository = new TopicRepository();
        repository.save(new Topic("topic-1", "Science"));

        assertTrue(repository.delete("topic-1"));
        assertFalse(repository.delete("topic-1"));
        assertTrue(repository.findAll().isEmpty());
    }

    @Test
    void findAllReturnsSnapshotRatherThanInternalList() {
        TopicRepository repository = new TopicRepository();
        repository.save(new Topic("topic-1", "Science"));

        List<Topic> result = repository.findAll();
        result.clear();

        assertEquals(1, repository.findAll().size());
    }
}
