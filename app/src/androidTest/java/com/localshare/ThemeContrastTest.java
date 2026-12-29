package com.localshare;

import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.switchmaterial.SwitchMaterial;

import org.junit.Test;
import org.junit.runner.RunWith;

/** Draws the real controls in both themes and measures the edge a person sees against the surface around it. */
@RunWith(AndroidJUnit4.class)
public class ThemeContrastTest {
    private static final double CONTROL = 3.0, TEXT = 4.5;
    private final StringBuilder problems = new StringBuilder();
    private String theme;

    private Context themed(int night) {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.uiMode = config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK | night;
        return new ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_LocalShare);
    }

    @Test
    public void controlsStandOutInBothThemes() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            check("light", themed(Configuration.UI_MODE_NIGHT_NO));
            check("dark", themed(Configuration.UI_MODE_NIGHT_YES));
        });
        assertTrue(problems.toString(), problems.length() == 0);
    }

    private void check(String name, Context context) {
        theme = name;
        int surface = context.getColor(R.color.surface);
        View home = LayoutInflater.from(context).inflate(R.layout.tab_home, null);
        View settings = LayoutInflater.from(context).inflate(R.layout.tab_settings, null);
        allStates("filled button", home.findViewById(R.id.btnStart), surface);
        allStates("outlined button", settings.findViewById(R.id.btnGrantAllFilesAccess), surface);
        allStates("theme choice", settings.findViewById(R.id.btnThemeSystem), surface);
        texts("filled button", home.findViewById(R.id.btnStart), context.getColor(R.color.primary), context.getColor(R.color.surface_alt));

        SwitchMaterial toggle = settings.findViewById(R.id.switchFtpSecure);
        for (int[] state : new int[][]{{android.R.attr.state_enabled}, {android.R.attr.state_enabled, android.R.attr.state_checked}}) {
            double best = Math.max(contrast(in(toggle.getThumbTintList(), state), surface), contrast(in(toggle.getTrackTintList(), state), surface));
            expect(CONTROL, best, "switch " + (state.length == 1 ? "off" : "on"));
        }

        Context dialog = new MaterialAlertDialogBuilder(context).getContext();
        View form = LayoutInflater.from(dialog).inflate(R.layout.dialog_account, null);
        allStates("text field", form.findViewById(R.id.tilAccountPass), surface);
        MaterialButton positive = new MaterialButton(dialog, null, androidx.appcompat.R.attr.buttonBarPositiveButtonStyle);
        texts("dialog button", positive, surface, surface);
        for (int attr : new int[]{androidx.appcompat.R.attr.colorControlNormal, androidx.appcompat.R.attr.colorControlActivated}) {
            TypedValue value = new TypedValue();
            dialog.getTheme().resolveAttribute(attr, value, true);
            expect(CONTROL, contrast(value.resourceId != 0 ? dialog.getColorStateList(value.resourceId).getDefaultColor() : value.data, surface), "dialog radio button");
        }
    }

    private void allStates(String name, View view, int surface) {
        expect(CONTROL, edge(view, surface), name + ", normal");
        view.setPressed(true);
        expect(CONTROL, edge(view, surface), name + ", pressed");
        view.setPressed(false);
        view.setFocusableInTouchMode(true);
        assertTrue(name + " takes focus", view.requestFocus());
        expect(CONTROL, edge(view, surface), name + ", focused");
        view.clearFocus();
        view.setEnabled(false);
        expect(CONTROL, edge(view, surface), name + ", disabled");
        view.setEnabled(true);
    }

    private void texts(String name, TextView view, int fill, int disabledFill) {
        view.setEnabled(true);
        expect(TEXT, contrast(view.getCurrentTextColor(), fill), name + " text");
        view.setEnabled(false);
        expect(TEXT, contrast(view.getCurrentTextColor(), disabledFill), name + " text, disabled");
        view.setEnabled(true);
    }

    /** The strongest contrast found in the first few pixels in from the left edge, half way down. */
    private static double edge(View view, int surface) {
        float density = view.getResources().getDisplayMetrics().density;
        view.measure(View.MeasureSpec.makeMeasureSpec((int) (300 * density), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
        view.jumpDrawablesToCurrentState();
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(surface);
        view.draw(canvas);
        double best = 1;
        for (int x = 0; x < 4 * density; x++) best = Math.max(best, contrast(bitmap.getPixel(x, bitmap.getHeight() / 2), surface));
        return best;
    }

    private static int in(ColorStateList colors, int[] state) {
        return colors.getColorForState(state, Color.TRANSPARENT);
    }

    private static double contrast(int color, int background) {
        return ColorUtils.calculateContrast(ColorUtils.compositeColors(color, background), background);
    }

    private void expect(double minimum, double actual, String what) {
        String line = String.format(java.util.Locale.US, "%s: %s %.2f (needs %.1f)", theme, what, actual, minimum);
        android.util.Log.i("ThemeContrast", line);
        if (actual < minimum) problems.append(line).append('\n');
    }
}
