package com.localshare.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.localshare.R;
import com.localshare.server.ServerRuntime;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

public class LogAdapter extends RecyclerView.Adapter<LogAdapter.VH> {
    private static final int MAX_ITEMS = 300;
    private final List<ServerRuntime.LogEntry> items = new ArrayList<>();
    private final DateFormat timeFormat = DateFormat.getTimeInstance(DateFormat.MEDIUM);

    public void setItems(List<ServerRuntime.LogEntry> list) {
        items.clear();
        items.addAll(list);
        notifyDataSetChanged();
    }

    public void addEntry(ServerRuntime.LogEntry entry) {
        items.add(0, entry);
        notifyItemInserted(0);
        if (items.size() > MAX_ITEMS) {
            items.remove(MAX_ITEMS);
            notifyItemRemoved(MAX_ITEMS);
        }
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_log, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        ServerRuntime.LogEntry entry = items.get(position);
        holder.time.setText(timeFormat.format(new Date(entry.timestamp)));
        holder.ip.setText("127.0.0.1".equals(entry.clientIp) ? "This phone" : entry.clientIp);
        holder.message.setText(entry.message);
        switch (entry.tag) {
            case "SERVER": UiUtil.chip(holder.tag, "Server", R.color.success, R.color.success_soft); break;
            case "STOPPED": UiUtil.chip(holder.tag, "Server", R.color.text_muted, R.color.surface_alt); break;
            case "APPROVED": UiUtil.chip(holder.tag, "Approved", R.color.success, R.color.success_soft); break;
            case "DENIED": UiUtil.chip(holder.tag, "Blocked", R.color.danger, R.color.danger_soft); break;
            case "DOWNLOAD": UiUtil.chip(holder.tag, "Download", R.color.primary, R.color.primary_soft); break;
            case "UPLOAD": UiUtil.chip(holder.tag, "Upload", R.color.primary, R.color.primary_soft); break;
            case "LOGIN": UiUtil.chip(holder.tag, "Sign-in", R.color.text_muted, R.color.surface_alt); break;
            case "ADMIN": UiUtil.chip(holder.tag, "Admin", R.color.warning, R.color.warning_soft); break;
            default: UiUtil.chip(holder.tag, entry.tag, R.color.text_muted, R.color.surface_alt);
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView tag, ip, time, message;

        VH(View view) {
            super(view);
            tag = view.findViewById(R.id.tvLogTag);
            ip = view.findViewById(R.id.tvLogIp);
            time = view.findViewById(R.id.tvLogTime);
            message = view.findViewById(R.id.tvLogMessage);
        }
    }
}
