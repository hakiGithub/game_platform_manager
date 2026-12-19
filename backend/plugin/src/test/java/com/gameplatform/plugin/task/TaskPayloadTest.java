package com.gameplatform.plugin.task;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskPayloadTest {

    @Test
    void copiesInputAndExposesAReadOnlySnapshotIncludingNullValues() {
        Map<String, Object> source = new HashMap<>();
        source.put("instanceId", 42);
        source.put("optional", null);

        TaskPayload payload = new TaskPayload(source);
        source.put("instanceId", 99);

        assertEquals(42, payload.get("instanceId"));
        assertTrue(payload.asMap().containsKey("optional"));
        assertNull(payload.asMap().get("optional"));
        assertThrows(UnsupportedOperationException.class, () -> payload.asMap().put("x", "y"));
    }

    @Test
    void nullInputBehavesAsEmptyPayload() {
        TaskPayload payload = new TaskPayload(null);

        assertTrue(payload.asMap().isEmpty());
        assertFalse(payload.containsKey("missing"));
        assertNull(payload.getString("missing"));
        assertEquals("fallback", payload.getString("missing", "fallback"));
        assertEquals(7, payload.getInteger("missing", 7));
        assertEquals(9L, payload.getLong("missing", 9L));
        assertTrue(payload.getBoolean("missing", true));
    }

    @Test
    void convertsCommonPrimitiveValues() {
        TaskPayload payload = new TaskPayload(Map.of(
                "int", "12",
                "long", 34,
                "bad", "not-a-number",
                "bool", "true"
        ));

        assertEquals(12, payload.getInteger("int"));
        assertEquals(34L, payload.getLong("long"));
        assertTrue(payload.getBoolean("bool"));
        assertNull(payload.getInteger("bad"));
    }
}
