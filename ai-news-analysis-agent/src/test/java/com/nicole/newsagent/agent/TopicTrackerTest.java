package com.nicole.newsagent.agent;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class TopicTrackerTest {

    @Test
    void tracksTopic() {
        TopicTracker tracker = new TopicTracker();

        tracker.trackTopic("Technology");

        assertEquals(List.of("Technology"), tracker.getTrackedTopics());
    }

    @Test
    void trackingSameTopicTwiceDoesNotAddDuplicate() {
        TopicTracker tracker = new TopicTracker();

        tracker.trackTopic("Technology");
        tracker.trackTopic("Technology");

        assertEquals(List.of("Technology"), tracker.getTrackedTopics());
    }

    @Test
    void untracksExistingTopicAndIgnoresMissingTopic() {
        TopicTracker tracker = new TopicTracker();
        tracker.trackTopic("Technology");

        tracker.untrackTopic("missing");
        assertEquals(List.of("Technology"), tracker.getTrackedTopics());

        tracker.untrackTopic("Technology");
        assertTrue(tracker.getTrackedTopics().isEmpty());
    }

    @Test
    void getTrackedTopicsReturnsSnapshot() {
        TopicTracker tracker = new TopicTracker();
        tracker.trackTopic("Technology");

        List<String> result = tracker.getTrackedTopics();
        result.clear();

        assertEquals(List.of("Technology"), tracker.getTrackedTopics());
    }

    @Test
    void notifiesObserversWithTopicAndArticleCount() {
        TopicTracker tracker = new TopicTracker();
        AtomicReference<String> receivedTopic = new AtomicReference<>();
        AtomicInteger receivedCount = new AtomicInteger(-1);

        tracker.addObserver((topic, count) -> {
            receivedTopic.set(topic);
            receivedCount.set(count);
        });

        tracker.notifyObservers("Technology", 4);

        assertEquals("Technology", receivedTopic.get());
        assertEquals(4, receivedCount.get());
    }
}
