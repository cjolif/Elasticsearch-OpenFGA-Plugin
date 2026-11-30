package net.j.elasticsearch.openfga.extractor;

import org.elasticsearch.common.settings.Settings;
import org.elasticsearch.common.util.concurrent.ThreadContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UserContextExtractorTest {

    private UserContextExtractor extractor;
    private ThreadContext threadContext;

    @BeforeEach
    void setUp() {
        extractor = new UserContextExtractor("X-User-ID");
        threadContext = new ThreadContext(Settings.EMPTY);
    }

    @Test
    void testExtractUserId() {
        threadContext.putHeader("X-User-ID", "alice");

        String userId = extractor.extractUserId(threadContext);

        assertEquals("alice", userId);
    }

    @Test
    void testExtractUserId_WithWhitespace() {
        threadContext.putHeader("X-User-ID", "  bob  ");

        String userId = extractor.extractUserId(threadContext);

        assertEquals("bob", userId);
    }

    @Test
    void testExtractUserId_NotFound() {
        String userId = extractor.extractUserId(threadContext);

        assertNull(userId);
    }

    @Test
    void testExtractUserId_EmptyHeader() {
        threadContext.putHeader("X-User-ID", "");

        String userId = extractor.extractUserId(threadContext);

        assertNull(userId);
    }

    @Test
    void testExtractUserId_NullThreadContext() {
        String userId = extractor.extractUserId(null);

        assertNull(userId);
    }

    @Test
    void testIsValidUserId() {
        assertTrue(extractor.isValidUserId("alice"));
        assertTrue(extractor.isValidUserId("user-123"));
        assertFalse(extractor.isValidUserId(null));
        assertFalse(extractor.isValidUserId(""));
        assertFalse(extractor.isValidUserId("   "));
    }

    @Test
    void testGetUserHeaderName() {
        assertEquals("X-User-ID", extractor.getUserHeaderName());
    }

    @Test
    void testCustomHeaderName() {
        UserContextExtractor customExtractor = new UserContextExtractor("X-Custom-User");
        threadContext.putHeader("X-Custom-User", "charlie");

        String userId = customExtractor.extractUserId(threadContext);

        assertEquals("charlie", userId);
    }

    @Test
    void testConstructorValidation() {
        assertThrows(IllegalArgumentException.class, () -> {
            new UserContextExtractor(null);
        });

        assertThrows(IllegalArgumentException.class, () -> {
            new UserContextExtractor("");
        });
    }
}
