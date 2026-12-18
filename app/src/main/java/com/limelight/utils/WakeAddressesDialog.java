package com.limelight.utils;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.limelight.R;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.wol.WakeAddresses;

import java.util.List;

/** Edits a PC's "Other wake addresses": MACs of its other adapters, woken along with the serverinfo MAC. */
public final class WakeAddressesDialog {
    private WakeAddressesDialog() {}

    public static void show(final Activity activity, final ComputerDetails computer) {
        final WakeAddresses store = new WakeAddresses(activity);
        final int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(padding, padding / 2, padding, 0);

        TextView help = new TextView(activity);
        help.setText(R.string.wake_addresses_help);
        form.addView(help);

        final EditText field = new EditText(activity);
        field.setHint("00:11:22:33:44:55");
        field.setContentDescription(activity.getString(R.string.pcview_menu_wake_addresses));
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setText(WakeAddresses.toText(store.load(computer.uuid), "\n"));
        form.addView(field);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.pcview_menu_wake_addresses))
                .setView(form)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        // Keep the dialog open on a typing mistake
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    List<String> macs = WakeAddresses.parse(field.getText().toString());
                    if (macs == null) {
                        field.setError(activity.getString(R.string.wake_addresses_invalid));
                        return;
                    }
                    store.store(computer.uuid, macs);
                    dialog.dismiss();
                });
            }
        });
        dialog.show();
    }
}
