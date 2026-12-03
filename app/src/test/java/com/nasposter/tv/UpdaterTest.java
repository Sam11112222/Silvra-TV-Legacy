package com.nasposter.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class UpdaterTest {

    @Test public void comparesSemanticVersions() {
        assertTrue(Updater.isNewer("v2.1.0", "2.0.0"));
        assertTrue(Updater.isNewer("v2.0.10", "2.0.9"));
        assertFalse(Updater.isNewer("v2.0.0", "2.0.0"));
        assertFalse(Updater.isNewer("2.0", "2.0.0"));
        assertFalse(Updater.isNewer("v1.9.0", "2.0.0"));
        assertTrue(Updater.isNewer("2.1.0", "2.1.0-beta"));
        assertFalse(Updater.isNewer("2.1.0-beta", "2.1.0"));
        assertFalse(Updater.isNewer("nightly", "2.0.0"));
        assertEquals(0, Updater.compare("v2.0.0+7", "2.0.0"));
    }

    @Test public void parsesReleaseAndPicksTheApk() throws Exception {
        String json = "{\"tag_name\":\"v2.1.0\",\"name\":\"Legacy 2.1.0\",\"body\":\"Line 1\\r\\nLine 2\",\"assets\":["
                + "{\"name\":\"notes.txt\",\"browser_download_url\":\"https://github.com/o/r/releases/download/v2.1.0/notes.txt\",\"size\":10},"
                + "{\"name\":\"Silvra-TV-Legacy-Android4.4.apk\",\"browser_download_url\":\"https://github.com/o/r/releases/download/v2.1.0/Silvra-TV-Legacy-Android4.4.apk\",\"size\":25000000}]}";
        Updater.Release r = Updater.parse(json);
        assertEquals("2.1.0", r.version);
        assertEquals("Silvra-TV-Legacy-Android4.4.apk", r.apkName);
        assertEquals(25000000L, r.apkSize);
        assertEquals("Line 1\nLine 2", r.notes);
        try {
            Updater.parse("{\"tag_name\":\"v2.1.0\",\"assets\":[]}");
            fail("a release without an APK must be rejected");
        } catch (Updater.UpdateException e) {
            assertEquals(Updater.Kind.NO_APK, e.kind);
        }
    }

    @Test public void buildsTheReleaseUrl() {
        assertEquals("https://api.github.com/repos/" + UpdateConfig.GITHUB_OWNER + "/" + UpdateConfig.GITHUB_REPO + "/releases/latest",
                UpdateConfig.latestUrl());
    }
}
