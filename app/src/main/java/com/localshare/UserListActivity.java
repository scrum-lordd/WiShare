package com.localshare;

import android.content.Intent;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.localshare.domain.model.User;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.UserDao;
import com.localshare.ui.UiUtil;

import java.util.ArrayList;
import java.util.List;

public class UserListActivity extends AppCompatActivity {
    private final UserListAdapter adapter = new UserListAdapter();
    private View tvNoUsers;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_user_list);
        ((MaterialToolbar) findViewById(R.id.toolbar)).setNavigationOnClickListener(v -> finish());
        tvNoUsers = findViewById(R.id.tvNoUsers);
        RecyclerView rvUsers = findViewById(R.id.rvUsers);
        rvUsers.setLayoutManager(new LinearLayoutManager(this));
        rvUsers.setAdapter(adapter);
    }

    @Override
    protected void onResume() {
        super.onResume();
        new Thread(() -> {
            List<User> users = new UserDao(DbHelper.get(this)).listAll();
            runOnUiThread(() -> {
                adapter.items = users;
                adapter.notifyDataSetChanged();
                tvNoUsers.setVisibility(users.isEmpty() ? View.VISIBLE : View.GONE);
            });
        }).start();
    }

    static void bindStatus(TextView chip, User user) {
        if (user.isBlocked()) UiUtil.chip(chip, user.getBlockStatusDescription(), R.color.danger, R.color.danger_soft);
        else if (!user.isApproved) UiUtil.chip(chip, "Not approved", R.color.warning, R.color.warning_soft);
        else if (user.isAdmin) UiUtil.chip(chip, "Admin", R.color.primary, R.color.primary_soft);
        else UiUtil.chip(chip, "Approved", R.color.success, R.color.success_soft);
    }

    private static class UserListAdapter extends RecyclerView.Adapter<UserListAdapter.VH> {
        private List<User> items = new ArrayList<>();

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_user_simple, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            User user = items.get(position);
            holder.initial.setText(UiUtil.initial(user.username));
            holder.name.setText(user.username);
            holder.lastLogin.setText(user.lastLogin > 0 ? "Signed in " + DateUtils.getRelativeTimeSpanString(user.lastLogin) : "Not signed in");
            bindStatus(holder.status, user);
            holder.itemView.setOnClickListener(v -> v.getContext().startActivity(
                    new Intent(v.getContext(), UserDetailActivity.class).putExtra(UserDetailActivity.EXTRA_USER_ID, user.id)));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final TextView initial, name, status, lastLogin;

            VH(View view) {
                super(view);
                initial = view.findViewById(R.id.tvUserInitial);
                name = view.findViewById(R.id.tvUsername);
                status = view.findViewById(R.id.tvUserStatus);
                lastLogin = view.findViewById(R.id.tvUserLastLogin);
            }
        }
    }
}
