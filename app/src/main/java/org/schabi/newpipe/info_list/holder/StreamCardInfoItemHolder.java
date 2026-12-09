package org.schabi.newpipe.info_list.holder;

import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.info_list.InfoItemBuilder;
import org.schabi.newpipe.local.history.HistoryRecordManager;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.image.CoilHelper;

/**
 * Card layout for stream: a big thumbnail, then the uploader avatar, the title and one line
 * with uploader, views and date.
 */
public class StreamCardInfoItemHolder extends StreamInfoItemHolder {
    private final ImageView itemUploaderAvatarView;
    private final View itemMoreButton;

    public StreamCardInfoItemHolder(final InfoItemBuilder infoItemBuilder, final ViewGroup parent) {
        super(infoItemBuilder, R.layout.list_stream_card_item, parent);
        itemUploaderAvatarView = itemView.findViewById(R.id.itemUploaderAvatarView);
        itemUploaderAvatarView.setClipToOutline(true);
        itemUploaderAvatarView.setBackgroundResource(R.drawable.avatar_circle_bg);
        itemMoreButton = itemView.findViewById(R.id.itemMoreButton);
    }

    @Override
    public void updateFromItem(final InfoItem infoItem,
                               final HistoryRecordManager historyRecordManager) {
        super.updateFromItem(infoItem, historyRecordManager);
        if (!(infoItem instanceof StreamInfoItem)) {
            return;
        }
        final StreamInfoItem item = (StreamInfoItem) infoItem;

        // the ⋮ button opens the same menu as a long press
        if (itemBuilder.getOnStreamSelectedListener() != null) {
            itemMoreButton.setVisibility(View.VISIBLE);
            itemMoreButton.setOnClickListener(v ->
                    itemBuilder.getOnStreamSelectedListener().held(item));
        } else {
            itemMoreButton.setVisibility(View.GONE);
        }

        // rounded duration badge instead of the plain background set by the parent
        itemDurationView.setBackgroundResource(R.drawable.duration_badge_bg);

        // "Uploader • views • date" in one line
        final CharSequence details = itemAdditionalDetails.getText();
        final String uploader = item.getUploaderName();
        if (!TextUtils.isEmpty(uploader) && !TextUtils.isEmpty(details)) {
            itemUploaderView.setText(Localization.concatenateStrings(uploader,
                    details.toString()));
            itemAdditionalDetails.setVisibility(View.GONE);
        } else {
            itemAdditionalDetails.setVisibility(View.VISIBLE);
        }

        if (item.getUploaderAvatars().isEmpty()) {
            itemUploaderAvatarView.setVisibility(View.GONE);
        } else {
            itemUploaderAvatarView.setVisibility(View.VISIBLE);
            CoilHelper.INSTANCE.loadAvatar(itemUploaderAvatarView, item.getUploaderAvatars());
        }
    }
}
