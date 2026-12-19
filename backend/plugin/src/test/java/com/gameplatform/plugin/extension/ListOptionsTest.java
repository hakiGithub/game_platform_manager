package com.gameplatform.plugin.extension;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListOptionsTest {

    @Test
    void builtQueriesAreIndependentSnapshots() {
        ListOptions.Builder builder = ListOptions.builder()
                .status("ACTIVE")
                .label("zone", "a")
                .limit(10);

        ListOptions first = builder.build();
        builder.status("INACTIVE").label("zone", "b").limit(20);
        ListOptions second = builder.build();

        assertNotSame(first, second);
        assertEquals("ACTIVE", first.getStatus());
        assertEquals("a", first.getLabelSelector().get("zone"));
        assertEquals(10, first.getLimit());
        assertEquals("INACTIVE", second.getStatus());
        assertEquals("b", second.getLabelSelector().get("zone"));
        assertEquals(20, second.getLimit());
    }

    @Test
    void nullCollectionsAreReplacedWithEmptyMutableCollections() {
        ListOptions options = new ListOptions()
                .setLabelSelector(null)
                .setSpecFilters(null);

        assertTrue(options.getLabelSelector().isEmpty());
        assertTrue(options.getSpecFilters().isEmpty());

        Map<String, String> labels = new HashMap<>();
        labels.put("env", "test");
        assertEquals("test", options.setLabelSelector(labels).getLabelSelector().get("env"));
    }
}
