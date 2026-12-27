package com.limelight.nvstream.http;

import com.limelight.utils.FrontendEntry;

import org.junit.Test;
import org.xmlpull.v1.XmlPullParserException;

import java.io.StringReader;
import java.util.List;
import java.util.Map;

import okhttp3.HttpUrl;

import static org.junit.Assert.*;

public class UpstreamIntegrationTest {
    @Test
    public void logOnlyThePathEvenForFailedRequests() {
        HttpUrl url = new HttpUrl.Builder().scheme("https").host("example.org")
                .addPathSegment("launch").addQueryParameter("rikey", "test")
                .addQueryParameter("uniqueid", "test").build();
        assertEquals("/launch", NvHTTP.requestLogPath(url));
    }

    @Test
    public void launchAndResumeEncodeFieldsOnce() {
        for (String verb : new String[] {"launch", "resume"}) {
            HttpUrl.Builder url = new HttpUrl.Builder().scheme("https").host("example.org").addPathSegment(verb);
            String name = "Télé + TV & 50% #1?=x";
            NvHTTP.addClientParameters(url, true, true, 1, 125, name, true, 5);
            NvHTTP.appendCommonQuery(url, "&core=a%2Bb");
            HttpUrl result = url.build();
            assertEquals(6, result.querySize());
            assertEquals(name, result.queryParameter("clientName"));
            assertEquals("1", result.queryParameter("virtualDisplay"));
            assertEquals("125", result.queryParameter("scaleFactor"));
            assertEquals("1", result.queryParameter("clientVrrRequested"));
            assertEquals("5", result.queryParameter("psmap"));
            assertEquals("a+b", result.queryParameter("core"));
        }
    }

    @Test
    public void stockHostAndUnreadyDriver() {
        HttpUrl.Builder url = new HttpUrl.Builder().scheme("https").host("example.org");
        NvHTTP.addClientParameters(url, false, true, 1, 150, null, false, 0);
        assertEquals(0, url.build().querySize());
        NvHTTP.addClientParameters(url, true, false, 1, 100, " ", false, 0);
        assertEquals(0, url.build().querySize());
        NvHTTP.addClientParameters(url, true, false, 0, 100, "", false, 0);
        assertEquals("0", url.build().queryParameter("virtualDisplay"));
    }

    @Test
    public void stableIdentityRetainsExistingShortcutAndExportKey() throws Exception {
        ComputerDetails saved = new ComputerDetails();
        saved.uuid = "existing-key";
        saved.rawAppList = "<root status_code=\"200\"><App><AppTitle>A &amp; B</AppTitle>" +
                "<ID>42</ID><UUID> game-id </UUID><ArtVersion> v2 </ArtVersion></App></root>";
        String entry = FrontendEntry.serialize(saved.uuid, "PC", "game-id", "Old name", 10);
        ComputerDetails fresh = new ComputerDetails();
        fresh.uuid = fresh.serverId = "ca-new-id";
        saved.update(fresh);
        assertEquals("existing-key", saved.uuid);
        assertTrue(saved.isCaTrustedIdentity());
        List<NvApp> apps = NvHTTP.getAppListByReader(new StringReader(saved.rawAppList));
        Map<String, String> parsed = FrontendEntry.parse(new StringReader(entry));
        assertTrue(FrontendEntry.exportedFor(parsed, saved.uuid));
        NvApp app = FrontendEntry.findApp(apps, parsed.get(FrontendEntry.KEY_APP_UUID), "10", "Old name");
        assertEquals(42, app.getAppId());
        assertEquals("A & B", app.getAppName());
        assertEquals("v2", app.getArtVersion());
    }

    @Test(expected = XmlPullParserException.class)
    public void rejectMalformedCachedAppDespiteExtensions() throws Exception {
        NvHTTP.getAppListByReader(new StringReader("<root status_code=\"200\"><App>" +
                "<AppTitle>Test</AppTitle><UUID>game-id</UUID><ID>oops</ID></App></root>"));
    }
}
