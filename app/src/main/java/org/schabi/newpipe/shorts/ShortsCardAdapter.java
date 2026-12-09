package org.schabi.newpipe.shorts;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.image.CoilHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Tall 9:16 cards of Shorts, for the home shelf and the Shorts grid.
 */
public class ShortsCardAdapter extends RecyclerView.Adapter<ShortsCardAdapter.CardHolder> {
    private final List<StreamInfoItem> items = new ArrayList<>();
    private final int fixedWidth;
    private int maxShown = Integer.MAX_VALUE;

    /**
     * Create the adapter.
     *
     * @param fixedWidth the width of each card in pixels, or 0 to fill the parent (grid)
     */
    public ShortsCardAdapter(final int fixedWidth) {
        this.fixedWidth = fixedWidth;
    }

    /**
     * Replace the shown Shorts.
     *
     * @param newItems the Shorts
     */
    @SuppressWarnings("NotifyDataSetChanged")
    public void setItems(@NonNull final List<StreamInfoItem> newItems) {
        items.clear();
        items.addAll(newItems);
        notifyDataSetChanged();
    }

    /**
     * Show only the first Shorts, the player still gets all of them.
     *
     * @param max how many cards to show
     */
    public void setMaxShown(final int max) {
        maxShown = max;
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    @NonNull
    @Override
    public CardHolder onCreateViewHolder(@NonNull final ViewGroup parent, final int viewType) {
        final View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_short_card, parent, false);
        if (fixedWidth > 0) {
            view.getLayoutParams().width = fixedWidth;
        }
        return new CardHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull final CardHolder holder, final int position) {
        final StreamInfoItem item = items.get(position);
        holder.title.setText(item.getName());
        if (item.getViewCount() >= 0) {
            holder.views.setText(Localization.shortViewCount(holder.itemView.getContext(),
                    item.getViewCount()));
            holder.views.setVisibility(View.VISIBLE);
        } else {
            holder.views.setVisibility(View.GONE);
        }
        CoilHelper.INSTANCE.loadThumbnail(holder.thumbnail, item.getThumbnails());
        holder.frame.setOnClickListener(v ->
                ShortsHelper.openShortsPlayer(v.getContext(), items, item));
    }

    @Override
    public int getItemCount() {
        return Math.min(items.size(), maxShown);
    }

    static final class CardHolder extends RecyclerView.ViewHolder {
        final View frame;
        final ImageView thumbnail;
        final TextView title;
        final TextView views;

        CardHolder(@NonNull final View itemView) {
            super(itemView);
            frame = itemView.findViewById(R.id.short_card_frame);
            frame.setClipToOutline(true);
            thumbnail = itemView.findViewById(R.id.short_card_thumbnail);
            title = itemView.findViewById(R.id.short_card_title);
            views = itemView.findViewById(R.id.short_card_views);
        }
    }
}
