package org.schabi.newpipe.fragments.list.kiosk;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.kiosk.KioskInfo;
import org.schabi.newpipe.extractor.kiosk.KioskList;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.shorts.ShortsCardAdapter;
import org.schabi.newpipe.shorts.ShortsFeedLoader;
import org.schabi.newpipe.util.KioskTranslator;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.ThemeHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;

/**
 * Home page: a row of category chips (the kiosks of the service), a shelf of Shorts and the
 * videos of the selected category.
 */
public class HomeFragment extends DefaultKioskFragment {
    private static final String TAG = "HomeFragment";

    @Nullable
    private View headerView;
    @Nullable
    private ChipGroup chipGroup;
    @Nullable
    private View shortsShelf;
    @Nullable
    private ShortsCardAdapter shortsAdapter;
    @Nullable
    private Disposable shortsDisposable;
    private int shortsLoadedForService = -1;
    private int chipsForService = -1;
    @Nullable
    private ForYouExtractor forYouExtractor;

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState == null || ForYouExtractor.KIOSK_ID.equals(kioskId)) {
            setForYou();
        }
    }

    private void setForYou() {
        kioskId = ForYouExtractor.KIOSK_ID;
        url = ForYouExtractor.URL;
        kioskTranslatedName = getString(R.string.home_for_you);
        name = kioskTranslatedName;
        currentNextPage = null;
    }

    private boolean isForYou() {
        return ForYouExtractor.KIOSK_ID.equals(kioskId);
    }

    @Override
    public Single<KioskInfo> loadResult(final boolean forceReload) {
        if (!isForYou()) {
            return super.loadResult(forceReload);
        }
        contentCountry = Localization.getPreferredContentCountry(requireContext());
        final Context appContext = requireContext().getApplicationContext();
        final int sid = serviceId;
        final String title = name;
        final ForYouExtractor cached = forYouExtractor;
        return Single.fromCallable(() -> {
            if (!forceReload && cached != null && cached.getServiceId() == sid) {
                return cached.toInfo();
            }
            final ForYouExtractor extractor =
                    ForYouExtractor.build(appContext, sid, title, forceReload);
            forYouExtractor = extractor;
            return extractor.toInfo();
        });
    }

    @Override
    public Single<ListExtractor.InfoItemsPage<StreamInfoItem>> loadMoreItemsLogic() {
        if (isForYou()) {
            return ForYouExtractor.loadMore(forYouExtractor, currentNextPage);
        }
        return super.loadMoreItemsLogic();
    }

    @Override
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);
        headerView = LayoutInflater.from(requireContext())
                .inflate(R.layout.home_header, itemsList, false);
        chipGroup = headerView.findViewById(R.id.home_chips);
        shortsShelf = headerView.findViewById(R.id.home_shorts_shelf);

        // 2x2 grid of Shorts, tapping one opens the player with all of them
        final RecyclerView shortsList = headerView.findViewById(R.id.home_shorts_list);
        shortsList.setLayoutManager(new GridLayoutManager(requireContext(), 2));
        shortsAdapter = new ShortsCardAdapter(0);
        shortsAdapter.setMaxShown(4);
        shortsList.setAdapter(shortsAdapter);

        chipsForService = -1;
        setupChips();
        // the views are new, so show the Shorts again
        shortsLoadedForService = -1;
        if (currentInfo != null) {
            loadShorts(currentInfo);
        }
    }

    @Override
    public void onDestroyView() {
        if (shortsDisposable != null) {
            shortsDisposable.dispose();
            shortsDisposable = null;
        }
        headerView = null;
        chipGroup = null;
        shortsShelf = null;
        shortsAdapter = null;
        super.onDestroyView();
    }

    @Override
    public void onResume() {
        final boolean serviceChanged =
                serviceId != ServiceHelper.getSelectedServiceId(requireContext());
        super.onResume();
        if (serviceChanged) {
            // the parent switched to the default kiosk of the new service
            forYouExtractor = null;
            setForYou();
            reloadContent();
        }
        setupChips();
    }

    @Nullable
    @Override
    protected Supplier<View> getListHeaderSupplier() {
        return () -> {
            if (headerView == null) {
                // should never happen, but never crash because of the header
                return new View(requireContext());
            }
            if (headerView.getParent() instanceof ViewGroup) {
                ((ViewGroup) headerView.getParent()).removeView(headerView);
            }
            return headerView;
        };
    }

    @Override
    public void startLoading(final boolean forceLoad) {
        if (forceLoad) {
            shortsLoadedForService = -1;
        }
        super.startLoading(forceLoad);
    }

    @Override
    public void handleResult(@NonNull final KioskInfo result) {
        super.handleResult(result);
        loadShorts(result);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Chips
    //////////////////////////////////////////////////////////////////////////*/

    private void setupChips() {
        if (chipGroup == null || chipsForService == serviceId || serviceId < 0) {
            return;
        }
        chipsForService = serviceId;
        chipGroup.removeAllViews();

        final List<String> kioskIds = new ArrayList<>();
        kioskIds.add(ForYouExtractor.KIOSK_ID);
        try {
            final KioskList kioskList = NewPipe.getService(serviceId).getKioskList();
            kioskIds.addAll(ForYouExtractor.sortedKioskIds(kioskList));
        } catch (final Exception e) {
            Log.w(TAG, "Could not get the kiosks", e);
        }

        final Context context = requireContext();
        final LayoutInflater inflater = LayoutInflater.from(context);
        final boolean light = ThemeHelper.isLightThemeSelected(context);
        final int strong = light ? Color.BLACK : Color.WHITE;
        final int weak = light ? Color.WHITE : Color.BLACK;
        final int[][] states = {{android.R.attr.state_checked}, {}};
        final ColorStateList background = new ColorStateList(states, new int[]{
                light ? 0xFF0F0F0F : 0xFFF1F1F1, light ? 0xFFF2F2F2 : 0xFF272727});
        final ColorStateList text = new ColorStateList(states, new int[]{weak, strong});

        for (final String id : kioskIds) {
            final Chip chip = (Chip) inflater.inflate(R.layout.chip, chipGroup, false);
            chip.setId(View.generateViewId());
            chip.setText(ForYouExtractor.KIOSK_ID.equals(id)
                    ? getString(R.string.home_for_you)
                    : KioskTranslator.getTranslatedKioskName(id, context));
            chip.setCheckable(true);
            chip.setCheckedIconVisible(false);
            chip.setChipStrokeWidth(0);
            chip.setChipBackgroundColor(background);
            chip.setTextColor(text);
            chip.setChipCornerRadius(getResources().getDisplayMetrics().density * 8);
            chip.setTag(id);
            chipGroup.addView(chip);
            chip.setChecked(id.equals(kioskId));
            chip.setOnClickListener(v -> selectKiosk(id));
        }
    }

    private void selectKiosk(@NonNull final String newKioskId) {
        if (chipGroup != null) {
            for (int i = 0; i < chipGroup.getChildCount(); i++) {
                final View child = chipGroup.getChildAt(i);
                if (child instanceof Chip) {
                    ((Chip) child).setChecked(newKioskId.equals(child.getTag()));
                }
            }
        }
        if (newKioskId.equals(kioskId) && currentInfo != null) {
            itemsList.smoothScrollToPosition(0);
            return;
        }
        if (ForYouExtractor.KIOSK_ID.equals(newKioskId)) {
            setForYou();
            startLoading(false);
            return;
        }
        try {
            final KioskList kioskList = NewPipe.getService(serviceId).getKioskList();
            kioskId = newKioskId;
            url = kioskList.getListLinkHandlerFactoryByType(newKioskId).fromId(newKioskId)
                    .getUrl();
            kioskTranslatedName = KioskTranslator.getTranslatedKioskName(newKioskId,
                    requireContext());
            name = kioskTranslatedName;
            currentNextPage = null;
            startLoading(false);
        } catch (final Exception e) {
            Log.w(TAG, "Could not open the kiosk " + newKioskId, e);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Shorts shelf
    //////////////////////////////////////////////////////////////////////////*/

    private void loadShorts(@NonNull final KioskInfo info) {
        if (shortsAdapter == null || shortsLoadedForService == serviceId) {
            return;
        }
        shortsLoadedForService = serviceId;
        if (shortsDisposable != null) {
            shortsDisposable.dispose();
        }
        shortsDisposable = ShortsFeedLoader.load(requireContext(), serviceId,
                        ShortsFeedLoader.getUploaders(info.getRelatedItems()), false)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(shorts -> {
                    if (shortsAdapter == null || shortsShelf == null) {
                        return;
                    }
                    shortsAdapter.setItems(shorts);
                    shortsShelf.setVisibility(shorts.isEmpty() ? View.GONE : View.VISIBLE);
                }, throwable -> {
                    Log.w(TAG, "Could not load the Shorts shelf", throwable);
                    if (shortsShelf != null) {
                        shortsShelf.setVisibility(View.GONE);
                    }
                });
    }
}
