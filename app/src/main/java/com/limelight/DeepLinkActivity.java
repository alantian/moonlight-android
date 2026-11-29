package com.limelight;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import com.limelight.computers.ComputerDatabaseManager;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.utils.CacheHelper;
import com.limelight.utils.DeepLinkParser;
import com.limelight.utils.Dialog;
import com.limelight.utils.UiHelper;

import java.io.StringReader;
import java.util.List;
import java.util.Locale;

/**
 * Handles moonlight://stream?host=&lt;name|uuid|address&gt;&amp;app=&lt;app name&gt; links
 * (same grammar and rules as the Qt client).
 *
 * Any web page or app can open such a link, so:
 *  - only the stream action exists; links never pair or quit (pair/quit links are rejected),
 *  - the host must already be known and paired locally (pinned server certificate);
 *    nothing is added or contacted before that check, and unknown hosts are rejected,
 *  - the user must confirm the stream (plain-text dialog naming the app and host)
 *    before anything contacts the host,
 *  - links are refused while a stream is already running in this app.
 * After confirmation, the request is handed to {@link ShortcutTrampoline} by an
 * explicit, in-app intent (UUID + app id), which wakes/polls the host, re-checks
 * that it reports PAIRED and asks before quitting another running app.
 */
public class DeepLinkActivity extends Activity {
    private AlertDialog confirmDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        UiHelper.notifyNewRootView(this);

        Intent intent = getIntent();
        Uri data = intent.getData();
        String link = data != null ? data.toString() : null;

        if (!Intent.ACTION_VIEW.equals(intent.getAction()) || !DeepLinkParser.isDeepLink(link)) {
            finish();
            return;
        }

        DeepLinkParser.StreamLink request = DeepLinkParser.parse(link);
        if (request == null) {
            // Malformed, missing/invalid host or app, or an unsupported action (pair, quit, ...)
            showError(getString(R.string.deeplink_invalid));
            return;
        }

        if (Game.isStreamActive()) {
            showError(getString(R.string.deeplink_stream_active));
            return;
        }

        // Resolve the host locally, without any network activity
        ComputerDetails computer = findPairedComputer(request.host);
        if (computer == null) {
            showError(getString(R.string.deeplink_not_paired, request.host));
            return;
        }

        NvApp app = findCachedApp(computer.uuid, request.app);
        if (app == null) {
            showError(getString(R.string.deeplink_app_not_found, request.app));
            return;
        }

        confirmStream(computer, app);
    }

    // Known computer matching the name, UUID or one of its addresses (case-insensitive,
    // like Qt's ComputerSeeker) that has a pinned server certificate from pairing.
    private ComputerDetails findPairedComputer(String host) {
        ComputerDatabaseManager dbManager = new ComputerDatabaseManager(this);
        try {
            String value = host.toLowerCase(Locale.ROOT);
            for (ComputerDetails details : dbManager.getAllComputers()) {
                if (matches(details, value)) {
                    boolean paired = details.serverCert != null && details.uuid != null && !details.uuid.isEmpty();
                    return paired ? details : null;
                }
            }
            return null;
        } finally {
            dbManager.close();
        }
    }

    private static boolean matches(ComputerDetails details, String value) {
        if ((details.name != null && details.name.toLowerCase(Locale.ROOT).equals(value)) ||
                (details.uuid != null && details.uuid.toLowerCase(Locale.ROOT).equals(value))) {
            return true;
        }
        ComputerDetails.AddressTuple[] addresses = {
                details.localAddress, details.remoteAddress, details.manualAddress, details.ipv6Address
        };
        for (ComputerDetails.AddressTuple address : addresses) {
            if (address == null) {
                continue;
            }
            if (address.address.toLowerCase(Locale.ROOT).equals(value) ||
                    address.toString().toLowerCase(Locale.ROOT).equals(value)) {
                return true;
            }
        }
        return false;
    }

    // Real app with this name (case-insensitive, like Qt) in the host's cached app list
    private NvApp findCachedApp(String uuid, String appName) {
        try {
            String rawAppList = CacheHelper.readInputStreamToString(
                    CacheHelper.openCacheFileForInput(getCacheDir(), "applist", uuid));
            if (rawAppList.isEmpty()) {
                return null;
            }
            List<NvApp> appList = NvHTTP.getAppListByReader(new StringReader(rawAppList));
            String value = appName.toLowerCase(Locale.ROOT);
            for (NvApp app : appList) {
                // Vibeshine host controls (Terminate, Disconnect, Remote Input, ...) are never link targets
                if (app.isHostControl()) {
                    continue;
                }
                if (app.getAppName() != null && app.getAppName().toLowerCase(Locale.ROOT).equals(value)) {
                    return app;
                }
            }
        } catch (Exception e) {
            // No (or unreadable) cached app list
        }
        return null;
    }

    private void confirmStream(final ComputerDetails computer, final NvApp app) {
        // Plain text on purpose (never Html.fromHtml): the names come from the host
        // and the link, so markup in them must not be interpreted.
        confirmDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.deeplink_confirm_title)
                .setMessage(getString(R.string.deeplink_confirm_msg, app.getAppName(), computer.name))
                .setPositiveButton(R.string.yes, (dialog, which) -> startStream(computer, app))
                .setNegativeButton(R.string.no, (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish())
                .create();
        confirmDialog.setCanceledOnTouchOutside(false);
        confirmDialog.show();
    }

    private void startStream(ComputerDetails computer, NvApp app) {
        confirmDialog = null;

        // A stream may have started while the dialog was open
        if (Game.isStreamActive()) {
            showError(getString(R.string.deeplink_stream_active));
            return;
        }

        // Explicit in-app intent with resolved ids only: none of the link's text is forwarded
        Intent i = new Intent(this, ShortcutTrampoline.class);
        i.putExtra(AppView.UUID_EXTRA, computer.uuid);
        i.putExtra(AppView.NAME_EXTRA, computer.name);
        i.putExtra(Game.EXTRA_APP_ID, Integer.toString(app.getAppId()));
        i.putExtra(Game.EXTRA_APP_NAME, app.getAppName());
        i.putExtra(Game.EXTRA_APP_HDR, app.isHdrSupported());
        startActivity(i);
        finish();
    }

    private void showError(String message) {
        Dialog.displayDialog(this, getString(R.string.deeplink_error_title), message, true);
    }

    @Override
    protected void onStop() {
        super.onStop();

        // Never leave a pending confirmation behind (e.g. app switched away)
        if (confirmDialog != null) {
            confirmDialog.dismiss();
            confirmDialog = null;
        }
        Dialog.closeDialogs();
        finish();
    }
}
