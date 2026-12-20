package dev.mcstatus.watchtower.http.routes;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StaticRoutesTest {

    @Test
    void hashedAssetImmutable() {
        assertEquals(
                "public, max-age=31536000, immutable",
                StaticRoutes.cacheControl("assets/watchtower/web/assets/index-Ba12cd34.js"));
        assertEquals(
                "public, max-age=31536000, immutable",
                StaticRoutes.cacheControl("assets/index-Ba12cd34.css"));
        assertEquals(
                "public, max-age=31536000, immutable",
                StaticRoutes.cacheControl("assets/watchtower/web/assets/vendor-ZFGUEFwZ.js"));
        assertEquals(
                "public, max-age=31536000, immutable",
                StaticRoutes.cacheControl("assets/watchtower/web/assets/index-yXk1aU0_.js"));
        assertEquals(
                "public, max-age=31536000, immutable",
                StaticRoutes.cacheControl("assets/foo-ab-cd_ef.js"));
    }

    @Test
    void indexNoStore() {
        assertEquals("no-store", StaticRoutes.cacheControl("assets/watchtower/web/index.html"));
        assertEquals("no-store", StaticRoutes.cacheControl("index.html"));
    }

    @Test
    void unhashedJsNoStore() {
        assertEquals("no-store", StaticRoutes.cacheControl("assets/watchtower/web/app.js"));
        assertEquals("no-store", StaticRoutes.cacheControl("assets/watchtower/web/assets/theme.css"));
        assertEquals(
                "private, max-age=300",
                StaticRoutes.cacheControl("assets/watchtower/web/assets/watchtower-icon-simple.png"));
    }

    /** The licence list ships at the Desk root; a browser must show it, not download it. */
    @Test
    void textFilesShowAsText() {
        assertEquals("text/plain; charset=utf-8", StaticRoutes.contentTypeForWebAsset("third-party-licenses.txt"));
    }

    @Test
    void faviconPathsServeTheNewIcons() {
        assertEquals("assets/watchtower/web/favicon.ico", StaticRoutes.faviconResource("/favicon.ico"));
        assertEquals("image/x-icon", StaticRoutes.contentTypeForWebAsset("favicon.ico"));
        assertEquals("assets/watchtower/web/favicon-32.png", StaticRoutes.faviconResource("/favicon.png"));
        assertEquals(null, StaticRoutes.faviconResource("/favicon.svg"), "the svg, 32 px and touch icons use the plain file route");
        assertEquals("image/svg+xml", StaticRoutes.contentTypeForWebAsset("favicon.svg"));
        assertEquals("image/png", StaticRoutes.contentTypeForWebAsset("favicon-32.png"));
        assertEquals("image/png", StaticRoutes.contentTypeForWebAsset("apple-touch-icon.png"));
        assertEquals("private, max-age=300", StaticRoutes.cacheControl("assets/watchtower/web/favicon.svg"));
        assertEquals("private, max-age=300", StaticRoutes.cacheControl("assets/watchtower/web/favicon.ico"));
    }

    @Test
    void textFilesCacheLikeImages() {
        assertEquals("private, max-age=300", StaticRoutes.cacheControl("assets/watchtower/web/third-party-licenses.txt"));
    }
}
