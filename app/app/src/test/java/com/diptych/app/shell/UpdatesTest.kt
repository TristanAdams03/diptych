package com.diptych.app.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test fun comparesSemanticAndTaggedVersions() {
        assertTrue(isNewerRelease("v0.5.0", "0.4.0"))
        assertTrue(isNewerRelease("0.10.0", "0.4.0"))
        assertTrue(isNewerRelease("v0.4.1", "0.4.0"))
        assertFalse(isNewerRelease("v0.4.0", "0.4.0"))
        assertFalse(isNewerRelease("v0.3.9", "0.4.0"))
        assertFalse(isNewerRelease("v0.2.1-kh1-map", "0.4.0"))
        assertFalse(isNewerRelease(null, "0.4.0"))
        assertFalse(isNewerRelease("v0.5.0", ""))
    }

    @Test fun parsesReleasesIncludingPreReleasesAndModAssets() {
        val sample = """
            [
              {
                "tag_name": "v0.5.0-draft",
                "draft": true,
                "html_url": "https://example.com/draft",
                "assets": []
              },
              {
                "tag_name": "v0.4.0",
                "draft": false,
                "prerelease": true,
                "html_url": "https://github.com/TristanAdams03/diptych/releases/tag/v0.4.0",
                "assets": [
                  {"name": "Diptych-KH1-mod-v0.4.0.zip", "browser_download_url": "https://example.com/kh1.zip"},
                  {"name": "Diptych-TTW-mod-v0.4.0.zip", "browser_download_url": "https://example.com/ttw.zip"},
                  {"name": "Diptych-v0.4.0.apk", "browser_download_url": "https://example.com/app.apk"}
                ]
              }
            ]
        """.trimIndent()
        val snap = parseReleasesJson(sample, 1234L)!!
        assertEquals("v0.4.0", snap.latestTag)
        assertEquals("https://example.com/app.apk", snap.appUrl)
        assertEquals(ReleaseAsset("Diptych-KH1-mod-v0.4.0.zip", "https://example.com/kh1.zip", "v0.4.0"), snap.mods["kh1"])
        assertEquals(ReleaseAsset("Diptych-TTW-mod-v0.4.0.zip", "https://example.com/ttw.zip", "v0.4.0"), snap.mods["ttw"])
        assertEquals(1234L, snap.checkedAtMs)
    }

    @Test fun malformedJsonReturnsNull() {
        assertNull(parseReleasesJson("not json", 0L))
        assertNull(parseReleasesJson("[]", 0L))
    }

    @Test fun downloadedModPrefsRoundTrip() {
        val prefs = FakePrefs()
        assertNull(prefs.downloadedModName("kh1"))
        prefs.setDownloadedMod("kh1", "Diptych-KH1-mod-v0.4.0.zip", "v0.4.0")
        assertEquals("Diptych-KH1-mod-v0.4.0.zip", prefs.downloadedModName("kh1"))
        assertEquals("v0.4.0", prefs.downloadedModTag("kh1"))
    }
}
