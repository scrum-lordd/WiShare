package com.localshare.ui;

import android.content.res.ColorStateList;
import android.widget.TextView;

import androidx.annotation.ColorRes;

public final class UiUtil {
    private UiUtil() {}

    public static void chip(TextView view, String text, @ColorRes int foreground, @ColorRes int background) {
        view.setText(text);
        view.setTextColor(view.getContext().getColor(foreground));
        view.setBackgroundTintList(ColorStateList.valueOf(view.getContext().getColor(background)));
    }

    public static String initial(String name) {
        return name == null || name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
    }
}
