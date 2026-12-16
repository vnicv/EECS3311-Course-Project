package com.nicole.newsagent.sources;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NewsSourceFactoryTest {

    @Test
    void createsRssAdapterWithoutFetchingFromNetwork() {
        NewsSourceAdapter adapter =
                NewsSourceFactory.createAdapter("rSs", "technology");

        assertInstanceOf(RSSAdapter.class, adapter);
    }

    @Test
    void rejectsUnknownSourceType() {
        assertThrows(
                IllegalArgumentException.class,
                () -> NewsSourceFactory.createAdapter("not-a-source")
        );
    }
}
