package net.j.elasticsearch.openfga.filter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IndexAuthorizationFilterTest {

    private IndexAuthorizationFilter filter;

    @BeforeEach
    void setUp() {
        List<String> blacklist = Arrays.asList(".kibana*", ".elastic*", "logs-public-*");
        List<String> whitelist = Collections.emptyList();
        filter = new IndexAuthorizationFilter(blacklist, whitelist);
    }

    @Test
    void testBlacklistedIndex() {
        assertFalse(filter.shouldAuthorize(".kibana"));
        assertFalse(filter.shouldAuthorize(".kibana-7"));
        assertFalse(filter.shouldAuthorize(".elastic-123"));
        assertFalse(filter.shouldAuthorize("logs-public-app"));
    }

    @Test
    void testNonBlacklistedIndex() {
        assertTrue(filter.shouldAuthorize("documents"));
        assertTrue(filter.shouldAuthorize("files-2024"));
        assertTrue(filter.shouldAuthorize("user-data"));
    }

    @Test
    void testWhitelist() {
        List<String> blacklist = Collections.emptyList();
        List<String> whitelist = Arrays.asList("documents-*", "files-*");
        IndexAuthorizationFilter whitelistFilter = new IndexAuthorizationFilter(blacklist, whitelist);

        assertTrue(whitelistFilter.shouldAuthorize("documents-2024"));
        assertTrue(whitelistFilter.shouldAuthorize("files-private"));
        assertFalse(whitelistFilter.shouldAuthorize("logs-app"));
        assertFalse(whitelistFilter.shouldAuthorize("metrics"));
    }

    @Test
    void testBlacklistTakesPrecedence() {
        List<String> blacklist = Arrays.asList(".kibana*");
        List<String> whitelist = Arrays.asList(".kibana*", "documents-*");
        IndexAuthorizationFilter precedenceFilter = new IndexAuthorizationFilter(blacklist, whitelist);

        // Blacklist takes precedence
        assertFalse(precedenceFilter.shouldAuthorize(".kibana"));
        assertTrue(precedenceFilter.shouldAuthorize("documents-2024"));
    }

    @Test
    void testShouldAuthorizeAny() {
        String[] indices = {"documents-private", ".kibana", "files-2024"};

        assertTrue(filter.shouldAuthorizeAny(indices));
    }

    @Test
    void testShouldAuthorizeAny_AllBlacklisted() {
        String[] indices = {".kibana", ".elastic", "logs-public-app"};

        assertFalse(filter.shouldAuthorizeAny(indices));
    }

    @Test
    void testFilterIndicesToAuthorize() {
        String[] indices = {"documents-private", ".kibana", "files-2024", ".elastic"};

        String[] filtered = filter.filterIndicesToAuthorize(indices);

        assertEquals(2, filtered.length);
        assertTrue(Arrays.asList(filtered).contains("documents-private"));
        assertTrue(Arrays.asList(filtered).contains("files-2024"));
    }

    @Test
    void testEmptyIndices() {
        assertFalse(filter.shouldAuthorizeAny(new String[0]));
        assertFalse(filter.shouldAuthorizeAny(null));

        String[] filtered = filter.filterIndicesToAuthorize(new String[0]);
        assertEquals(0, filtered.length);
    }

    @Test
    void testNullIndex() {
        assertFalse(filter.shouldAuthorize(null));
        assertFalse(filter.shouldAuthorize(""));
    }

    @Test
    void testWildcardMatching() {
        List<String> blacklist = Arrays.asList("test-*-public");
        List<String> whitelist = Collections.emptyList();
        IndexAuthorizationFilter wildcardFilter = new IndexAuthorizationFilter(blacklist, whitelist);

        assertFalse(wildcardFilter.shouldAuthorize("test-app-public"));
        assertFalse(wildcardFilter.shouldAuthorize("test-api-public"));
        assertTrue(wildcardFilter.shouldAuthorize("test-private"));
        assertTrue(wildcardFilter.shouldAuthorize("test-app-private"));
    }
}
