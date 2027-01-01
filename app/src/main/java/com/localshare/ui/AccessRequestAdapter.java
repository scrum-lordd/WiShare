package com.localshare.ui;

import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.localshare.R;
import com.localshare.domain.model.AccessRequest;

import java.util.ArrayList;
import java.util.List;

public class AccessRequestAdapter extends RecyclerView.Adapter<AccessRequestAdapter.VH> {
    public interface Listener {
        void onApprove(AccessRequest request);

        void onReject(AccessRequest request);
    }

    private final Listener listener;
    private List<AccessRequest> items = new ArrayList<>();

    public AccessRequestAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setItems(List<AccessRequest> list) {
        items = list;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_access_request, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        AccessRequest request = items.get(position);
        holder.name.setText(request.username);
        holder.time.setText(DateUtils.getRelativeTimeSpanString(request.createdAt));
        holder.approve.setContentDescription("Approve " + request.username);
        holder.reject.setContentDescription("Decline " + request.username);
        holder.approve.setOnClickListener(v -> listener.onApprove(request));
        holder.reject.setOnClickListener(v -> listener.onReject(request));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView name, time;
        final View approve, reject;

        VH(View view) {
            super(view);
            name = view.findViewById(R.id.tvUsername);
            time = view.findViewById(R.id.tvTime);
            approve = view.findViewById(R.id.btnApprove);
            reject = view.findViewById(R.id.btnReject);
        }
    }
}
