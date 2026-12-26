package com.episteme.db;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MessagePackUtilTest {

    // A simple record for testing serialization
    public record TestRecord(String name, int age) {}

    @Test
    void testSerializeAndDeserialize() {
        TestRecord original = new TestRecord("Alice", 30);

        byte[] blob = MessagePackUtil.serialize(original);
        assertNotNull(blob);
        assertTrue(blob.length > 0);

        TestRecord deserialized = MessagePackUtil.deserialize(blob, TestRecord.class);
        assertEquals(original.name(), deserialized.name());
        assertEquals(original.age(), deserialized.age());
    }
}
