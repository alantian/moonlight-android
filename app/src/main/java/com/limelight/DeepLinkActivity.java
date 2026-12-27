package com.limelight;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;

import com.limelight.computers.ComputerDatabaseManager;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.utils.CacheHelper;
import com.limelight.utils.DeepLinkParser;
import com.limelight.utils.UiHelper;

import java.io.StringReader;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
    // Delay before the Yes button can be used, so a tap meant for the previous
    // screen (or a tapjacking overlay timed to the dialog) can't confirm the stream
    private static final int CONFIRM_ENABLE_DELAY_MS = 500;

    // The one dialog this activity shows (confirmation or error)
    private AlertDialog dialog;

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
            showError(getString(R.string.deeplink_invalid) + "\n\n" + getString(R.string.deeplink_host_rule));
            return;
        }

        if (Game.isStreamActive()) {
            showError(getString(R.string.deeplink_stream_active));
            return;
        }

        // Resolve the host locally, without any network activity
        List<ComputerDetails> candidates = findPairedComputers(request.host);
        if (candidates.isEmpty()) {
            showError(getString(R.string.deeplink_not_paired, request.host));
            return;
        }
        if (candidates.size() > 1) {
            showError(getString(R.string.deeplink_host_ambiguous, request.host));
            return;
        }
        ComputerDetails computer = candidates.get(0);

        NvApp app = findCachedApp(computer.uuid, request.app);
        if (app == null) {
            showError(getString(R.string.deeplink_app_not_found, request.app));
            return;
        }

        confirmStream(computer, app);
    }

    // Paired computers (pinned server certificate from pairing) matching the link's host,
    // case-insensitively as Qt's ComputerSeeker, without any network activity. Unpaired
    // computers are never candidates. A UUID match wins over a name match, which wins over
    // an address match; more than one result (distinct UUIDs) means the link is ambiguous.
    private List<ComputerDetails> findPairedComputers(String host) {
        ComputerDatabaseManager dbManager = new ComputerDatabaseManager(this);
        try {
            String value = host.toLowerCase(Locale.ROOT);
            // Names are compared NFC-normalized ("Büro" with a precomposed or a combining
            // umlaut), like iOS's NSString comparison and Qt's ComputerSeeker
            String nameValue = Normalizer.normalize(host, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
            List<ComputerDetails> paired = new ArrayList<>();
            for (ComputerDetails details : dbManager.getAllComputers()) {
                if (details.serverCert != null && details.uuid != null && !details.uuid.isEmpty()) {
                    paired.add(details);
                }
            }

            for (int tier = 0; tier < 3; tier++) {
                Map<String, ComputerDetails> byUuid = new LinkedHashMap<>();
                for (ComputerDetails details : paired) {
                    boolean match;
                    switch (tier) {
                        case 0:
                            match = details.uuid.equalsIgnoreCase(value) ||
                                    value.equalsIgnoreCase(details.serverId);
                            break;
                        case 1: match = details.name != null && Normalizer.normalize(details.name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).equals(nameValue); break;
                        default: match = matchesAddress(details, value); break;
                    }
                    if (match && !byUuid.containsKey(details.uuid.toLowerCase(Locale.ROOT))) {
                        byUuid.put(details.uuid.toLowerCase(Locale.ROOT), details);
                    }
                }
                if (!byUuid.isEmpty()) {
                    return new ArrayList<>(byUuid.values());
                }
            }
            return paired.subList(0, 0);
        } finally {
            dbManager.close();
        }
    }

    private static boolean matchesAddress(ComputerDetails details, String value) {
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
        dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.deeplink_confirm_title)
                .setMessage(getString(R.string.deeplink_confirm_msg, app.getAppName(), computer.name))
                .setPositiveButton(R.string.yes, (d, which) -> startStream(computer, app))
                .setNegativeButton(R.string.no, (d, which) -> finish())
                .setOnCancelListener(d -> finish())
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();

        // Ignore touches while another window covers the dialog (tapjacking)
        dialog.getWindow().getDecorView().setFilterTouchesWhenObscured(true);
        final Button yes = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        yes.setFilterTouchesWhenObscured(true);
        yes.setEnabled(false);
        yes.postDelayed(() -> yes.setEnabled(true), CONFIRM_ENABLE_DELAY_MS);
    }

    private void startStream(ComputerDetails computer, NvApp app) {
        dialog = null;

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
        if (isFinishing()) {
            return;
        }
        // Our own dialog rather than utils.Dialog: Dialog.closeDialogs() is global and
        // would also dismiss other activities' dialogs (e.g. a pairing PIN dialog).
        dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.deeplink_error_title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, (d, which) -> finish())
                .setOnCancelListener(d -> finish())
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    @Override
    protected void onStop() {
        super.onStop();

        // Never leave a pending confirmation behind (e.g. app switched away)
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        finish();
    }
}
