package com.localshare.ui;

import android.app.Activity;
import android.view.View;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import com.localshare.R;
import com.localshare.domain.service.AuthService;

/** Asks for a new password twice, plus a username when creating an account. */
public final class AccountDialog {
    public interface Action {
        /** Runs off the main thread. A thrown message is shown to the owner. */
        void run(String username, char[] password) throws Exception;
    }

    private AccountDialog() {}

    public static void show(Activity activity, String title, String confirmLabel, boolean askUsername, Action action, Runnable onDone) {
        View view = activity.getLayoutInflater().inflate(R.layout.dialog_account, null);
        TextInputLayout user = view.findViewById(R.id.tilAccountUser);
        TextInputLayout pass = view.findViewById(R.id.tilAccountPass);
        TextInputLayout confirm = view.findViewById(R.id.tilAccountConfirm);
        user.setVisibility(askUsername ? View.VISIBLE : View.GONE);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(view)
                .setPositiveButton(confirmLabel, null)
                .setNegativeButton("Cancel", null)
                .show();
        // Set after show() so a validation error keeps the dialog open.
        View positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positive.setOnClickListener(v -> {
            String username = text(user);
            String password = text(pass);
            user.setError(askUsername && (username.trim().length() < 3 || username.trim().length() > 32) ? "Use 3 to 32 characters" : null);
            pass.setError(password.length() < AuthService.MIN_PASSWORD_LENGTH ? "Use at least " + AuthService.MIN_PASSWORD_LENGTH + " characters" : null);
            confirm.setError(!password.equals(text(confirm)) ? "Passwords don’t match" : null);
            if (user.getError() != null || pass.getError() != null || confirm.getError() != null) return;
            positive.setEnabled(false);
            new Thread(() -> {
                String error = null;
                try {
                    action.run(username.trim(), password.toCharArray());
                } catch (Exception e) {
                    error = e.getMessage();
                }
                String result = error;
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed()) return;
                    positive.setEnabled(true);
                    if (result != null) {
                        (askUsername ? user : pass).setError(result);
                        return;
                    }
                    dialog.dismiss();
                    onDone.run();
                });
            }).start();
        });
    }

    private static String text(TextInputLayout field) {
        EditText input = field.getEditText();
        return input == null ? "" : input.getText().toString();
    }
}
