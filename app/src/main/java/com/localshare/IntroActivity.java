package com.localshare;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.button.MaterialButton;

/** First-run introduction. */
public class IntroActivity extends AppCompatActivity {
    private static final String PREFS = "wishare_prefs";
    private static final String KEY_INTRO_SHOWN = "intro_shown";
    private static final int[] ICONS = {R.drawable.ic_share, R.drawable.ic_shield, R.drawable.ic_folder, R.drawable.ic_speed, R.drawable.ic_person};
    private static final String[][] PAGES = {
            {"Share from your phone", "Your phone becomes a small file server. People nearby open an address or scan a QR code. Nothing is uploaded to a cloud."},
            {"Your files, your control", "Visitors sign in and ask for access. You approve or decline, and can take access back at any time."},
            {"Manage files from a browser", "Add an admin account to upload, rename and delete files from a computer."},
            {"See what’s happening", "Check who is connected, what was downloaded and which attempts were blocked."},
            {"Made by", "Made with love in India."}};
    private static final String[][] TEAM = {
            {"Pankaj Kumar", "https://github.com/PankajKumarYdv"}, {"Priyanshu Kumar", "https://github.com/priyanshukur"},
            {"Priya Bharti", "https://github.com/priyaabharti"}, {"Saurav Pandey", "https://github.com/SauravPandey56"}};

    static boolean wasShown(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_INTRO_SHOWN, false);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_intro);
        ViewPager2 pager = findViewById(R.id.introPager);
        MaterialButton btnNext = findViewById(R.id.btnNext);
        View btnSkip = findViewById(R.id.btnSkip);
        TextView tvStep = findViewById(R.id.tvIntroStep);
        pager.setAdapter(new PageAdapter());
        OnBackPressedCallback previousPage = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                pager.setCurrentItem(pager.getCurrentItem() - 1);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, previousPage);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                boolean last = position == PAGES.length - 1;
                tvStep.setText((position + 1) + " of " + PAGES.length);
                btnNext.setText(last ? "Get started" : "Next");
                btnSkip.setVisibility(last ? View.INVISIBLE : View.VISIBLE);
                previousPage.setEnabled(position > 0);
            }
        });
        btnSkip.setOnClickListener(v -> finishIntro());
        btnNext.setOnClickListener(v -> {
            if (pager.getCurrentItem() == PAGES.length - 1) finishIntro();
            else pager.setCurrentItem(pager.getCurrentItem() + 1);
        });
    }

    private void finishIntro() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_INTRO_SHOWN, true).apply();
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException noBrowser) {
            // Nothing to open the link with; the address is visible on screen.
        }
    }

    private class PageAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override
        public int getItemViewType(int position) {
            return position;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int page) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_intro, parent, false);
            ((ImageView) view.findViewById(R.id.introIcon)).setImageResource(ICONS[page]);
            ((TextView) view.findViewById(R.id.introTitle)).setText(PAGES[page][0]);
            ((TextView) view.findViewById(R.id.introBody)).setText(PAGES[page][1]);
            if (page == PAGES.length - 1) {
                LinearLayout content = view.findViewById(R.id.introContent);
                for (String[] member : TEAM) {
                    MaterialButton link = new MaterialButton(parent.getContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
                    link.setText(member[0]);
                    link.setContentDescription(member[0] + " on GitHub");
                    link.setOnClickListener(v -> openUrl(member[1]));
                    content.addView(link, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
            return new RecyclerView.ViewHolder(view) {};
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {}

        @Override
        public int getItemCount() {
            return PAGES.length;
        }
    }
}
