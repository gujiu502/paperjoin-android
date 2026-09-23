package com.paperjoin.app;

import android.content.pm.Signature;
import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URL;

@SuppressWarnings("deprecation")
public final class AppUpdaterTest extends AndroidTestCase {
    private static final String ROOT = "https://github.com/gujiu502/paperjoin-android/releases/download/v1.2.3/";
    private static final String NAME = "PaperJoin-1.2.3.apk";
    private static final String HASH = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    public void testStableReleaseAndUnsafeMetadata() throws Exception {
        AppUpdater.Release parsed = AppUpdater.parseRelease(release().toString());
        assertEquals(1002003L, parsed.code);
        assertEquals("1.2.3", parsed.version);
        assertEquals(ROOT + NAME, parsed.apkUrl);
        assertNull(AppUpdater.parseRelease(release().put("prerelease", true).toString()));
        assertNull(AppUpdater.parseRelease(release().put("draft", true).toString()));

        for (String tag : new String[] {"v1.2.3-beta", "v1.2.3/../4", "v1.2", "v1000.0.0", "v01.2.3"})
            reject(release().put("tag_name", tag));
        for (String url : new String[] {"http://github.com/gujiu502/paperjoin-android/releases/download/v1.2.3/" + NAME,
                "https://github.com/another/repo/releases/download/v1.2.3/" + NAME,
                ROOT + NAME + "?redirect=evil", "https://github.com.evil.test/" + NAME,
                "https://github.com@evil.test/" + NAME}) {
            JSONObject metadata = release();
            metadata.getJSONArray("assets").getJSONObject(0).put("browser_download_url", url);
            reject(metadata);
        }
        for (long size : new long[] {-1, 0, AppUpdater.MAX_APK + 1}) {
            JSONObject metadata = release();
            metadata.getJSONArray("assets").getJSONObject(0).put("size", size);
            reject(metadata);
        }
        JSONObject duplicate = release();
        duplicate.getJSONArray("assets").put(asset(NAME, 100));
        reject(duplicate);
        reject(release().put("assets", new JSONArray().put(asset(NAME, 100))));
    }

    public void testChecksumRequiresExactUniqueFilename() throws Exception {
        assertEquals(HASH, AppUpdater.checksum(HASH + "  " + NAME + "\n", NAME));
        assertEquals(HASH, AppUpdater.checksum(HASH + " *" + NAME + "\r\n", NAME));
        for (String text : new String[] {HASH + "  ../" + NAME, HASH + "  wrong.apk", "invalid  " + NAME,
                HASH + "  " + NAME + "\n" + HASH + "  " + NAME}) {
            try { AppUpdater.checksum(text, NAME); fail("Unsafe checksum accepted"); }
            catch (IOException expected) { /* Required validation. */ }
        }
    }

    public void testOnlyHttpsGithubAssetRedirects() throws Exception {
        for (String host : new String[] {"release-assets.githubusercontent.com", "objects.githubusercontent.com",
                "github-releases.githubusercontent.com"})
            assertTrue(AppUpdater.safeRedirect(new URL("https://" + host + "/asset?signature=test"), ROOT + NAME));
        for (String url : new String[] {"http://release-assets.githubusercontent.com/asset",
                "https://release-assets.githubusercontent.com.evil.test/asset", "https://evil.test/asset",
                "https://evil@release-assets.githubusercontent.com/asset", "https://release-assets.githubusercontent.com:444/asset",
                "https://release-assets.githubusercontent.com/asset#fragment", "https://github.com/other/repo/asset"})
            assertFalse(AppUpdater.safeRedirect(new URL(url), ROOT + NAME));
        assertFalse(AppUpdater.safeRedirect(new URL("https://objects.githubusercontent.com/asset"),
                "https://api.github.com/repos/gujiu502/paperjoin-android/releases/latest"));
    }

    public void testSigningCertificatesMustMatch() {
        Signature first = new Signature(new byte[] {1, 2, 3}), other = new Signature(new byte[] {4, 5, 6});
        assertTrue(AppUpdater.sameSigners(new Signature[] {first}, new Signature[] {first}));
        assertTrue(AppUpdater.sameSigners(new Signature[] {first, other}, new Signature[] {other, first}));
        assertFalse(AppUpdater.sameSigners(new Signature[] {first}, new Signature[] {other}));
        assertFalse(AppUpdater.sameSigners(new Signature[] {first}, new Signature[] {first, other}));
        assertFalse(AppUpdater.sameSigners(null, new Signature[] {first}));
        assertFalse(AppUpdater.sameSigners(new Signature[] {null}, new Signature[] {null}));
        assertFalse(AppUpdater.sameSigners(new Signature[0], new Signature[0]));
    }

    private static JSONObject asset(String name, long size) throws Exception {
        return new JSONObject().put("name", name).put("size", size).put("browser_download_url", ROOT + name);
    }

    private static JSONObject release() throws Exception {
        return new JSONObject().put("tag_name", "v1.2.3").put("draft", false).put("prerelease", false)
                .put("assets", new JSONArray().put(asset(NAME, 100)).put(asset("SHA256SUMS", 100)));
    }

    private static void reject(JSONObject metadata) throws Exception {
        try { AppUpdater.parseRelease(metadata.toString()); fail("Unsafe release metadata accepted"); }
        catch (IOException expected) { /* Required validation. */ }
    }
}
