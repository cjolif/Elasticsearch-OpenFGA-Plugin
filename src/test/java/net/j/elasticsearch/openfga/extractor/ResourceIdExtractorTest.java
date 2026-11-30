package net.j.elasticsearch.openfga.extractor;

import net.j.elasticsearch.openfga.config.OpenFgaPluginSettings.MissingResourcePolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ResourceIdExtractorTest {

    private ResourceIdExtractor extractor;

    @BeforeEach
    void setUp() {
        extractor = new ResourceIdExtractor("resource_id", MissingResourcePolicy.DENY);
    }

    @Test
    void testExtractSimpleField() {
        Map<String, Object> doc = new HashMap<>();
        doc.put("resource_id", "doc-123");
        doc.put("title", "Test Document");

        ResourceIdExtractor.ResourceIdResult result = extractor.extract(doc, "es-doc-1");

        assertTrue(result.hasResourceId());
        assertEquals("doc-123", result.getResourceId());
        assertTrue(result.shouldCheck());
    }

    @Test
    void testExtractNestedField() {
        ResourceIdExtractor nestedExtractor = new ResourceIdExtractor(
            "metadata.resource_id",
            MissingResourcePolicy.DENY
        );

        Map<String, Object> metadata = new HashMap<>();
        metadata.put("resource_id", "nested-456");

        Map<String, Object> doc = new HashMap<>();
        doc.put("metadata", metadata);
        doc.put("title", "Test Document");

        ResourceIdExtractor.ResourceIdResult result = nestedExtractor.extract(doc, "es-doc-2");

        assertTrue(result.hasResourceId());
        assertEquals("nested-456", result.getResourceId());
        assertTrue(result.shouldCheck());
    }

    @Test
    void testMissingResourceId_DenyPolicy() {
        Map<String, Object> doc = new HashMap<>();
        doc.put("title", "Document without resource ID");

        ResourceIdExtractor.ResourceIdResult result = extractor.extract(doc, "es-doc-3");

        assertFalse(result.hasResourceId());
        assertFalse(result.shouldCheck());
        assertFalse(result.isDefaultAllow());
    }

    @Test
    void testMissingResourceId_AllowPolicy() {
        ResourceIdExtractor allowExtractor = new ResourceIdExtractor(
            "resource_id",
            MissingResourcePolicy.ALLOW
        );

        Map<String, Object> doc = new HashMap<>();
        doc.put("title", "Document without resource ID");

        ResourceIdExtractor.ResourceIdResult result = allowExtractor.extract(doc, "es-doc-4");

        assertFalse(result.hasResourceId());
        assertFalse(result.shouldCheck());
        assertTrue(result.isDefaultAllow());
    }

    @Test
    void testMissingResourceId_UseDocumentIdPolicy() {
        ResourceIdExtractor docIdExtractor = new ResourceIdExtractor(
            "resource_id",
            MissingResourcePolicy.USE_DOCUMENT_ID
        );

        Map<String, Object> doc = new HashMap<>();
        doc.put("title", "Document without resource ID");

        ResourceIdExtractor.ResourceIdResult result = docIdExtractor.extract(doc, "es-doc-5");

        assertTrue(result.hasResourceId());
        assertEquals("es-doc-5", result.getResourceId());
        assertTrue(result.shouldCheck());
    }

    @Test
    void testNumericResourceId() {
        Map<String, Object> doc = new HashMap<>();
        doc.put("resource_id", 12345);

        ResourceIdExtractor.ResourceIdResult result = extractor.extract(doc, "es-doc-6");

        assertTrue(result.hasResourceId());
        assertEquals("12345", result.getResourceId());
        assertTrue(result.shouldCheck());
    }

    @Test
    void testNullDocument() {
        ResourceIdExtractor.ResourceIdResult result = extractor.extract(null, "es-doc-7");

        assertFalse(result.hasResourceId());
        assertFalse(result.shouldCheck());
        assertFalse(result.isDefaultAllow());
    }

    @Test
    void testDeepNestedField() {
        ResourceIdExtractor deepExtractor = new ResourceIdExtractor(
            "level1.level2.resource_id",
            MissingResourcePolicy.DENY
        );

        Map<String, Object> level2 = new HashMap<>();
        level2.put("resource_id", "deep-789");

        Map<String, Object> level1 = new HashMap<>();
        level1.put("level2", level2);

        Map<String, Object> doc = new HashMap<>();
        doc.put("level1", level1);

        ResourceIdExtractor.ResourceIdResult result = deepExtractor.extract(doc, "es-doc-8");

        assertTrue(result.hasResourceId());
        assertEquals("deep-789", result.getResourceId());
        assertTrue(result.shouldCheck());
    }
}
