package com.localshare.ui;

import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.localshare.R;
import com.localshare.domain.model.SharedResource;
import com.localshare.storage.SafStorageGateway;

import java.util.ArrayList;
import java.util.List;

public class SharedResourceAdapter extends RecyclerView.Adapter<SharedResourceAdapter.VH> {
    public interface Listener {
        void onItemClick(SharedResource resource, View anchor);

        void onMenu(SharedResource resource, View anchor);
    }

    private final Listener listener;
    private List<SharedResource> items = new ArrayList<>();

    public SharedResourceAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setItems(List<SharedResource> list) {
        items = list;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_shared_resource, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        SharedResource item = items.get(position);
        String info = item.isFolder ? "Folder" : item.size > 0 ? Formatter.formatShortFileSize(holder.itemView.getContext(), item.size) : "File";
        if (item.addedAt > 0) {
            boolean root = item.parentOpaqueId == null;
            info += " · " + (root ? "Shared " : "") + DateUtils.formatDateTime(holder.itemView.getContext(), item.addedAt, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH);
        }
        holder.name.setText(item.displayName);
        holder.info.setText(info);
        holder.icon.setImageResource(item.isFolder ? R.drawable.ic_folder : iconFor(item.displayName));
        holder.menu.setContentDescription("Options for " + item.displayName);
        holder.itemView.setOnClickListener(v -> listener.onItemClick(item, holder.menu));
        holder.menu.setOnClickListener(v -> listener.onMenu(item, v));
    }

    private static int iconFor(String name) {
        String mime = SafStorageGateway.getMimeFromExtension(name);
        if (mime.startsWith("image/")) return R.drawable.ic_image;
        if (mime.startsWith("video/")) return R.drawable.ic_video;
        if (mime.startsWith("audio/")) return R.drawable.ic_audio;
        return R.drawable.ic_file;
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name, info;
        final View menu;

        VH(View view) {
            super(view);
            icon = view.findViewById(R.id.ivItemIcon);
            name = view.findViewById(R.id.tvItemName);
            info = view.findViewById(R.id.tvItemInfo);
            menu = view.findViewById(R.id.btnItemMenu);
        }
    }
}
