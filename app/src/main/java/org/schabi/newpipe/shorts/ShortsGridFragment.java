package org.schabi.newpipe.shorts;

import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import org.schabi.newpipe.R;
import org.schabi.newpipe.util.ServiceHelper;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.Disposable;

/**
 * A grid of tall Shorts cards; tapping one opens the vertical Shorts player.
 */
public class ShortsGridFragment extends Fragment {
    private static final String TAG = "ShortsGridFragment";

    @Nullable
    private ShortsCardAdapter adapter;
    @Nullable
    private SwipeRefreshLayout refreshLayout;
    @Nullable
    private ProgressBar loadingView;
    @Nullable
    private TextView emptyView;
    @Nullable
    private Disposable disposable;
    private int loadedServiceId = -1;

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_shorts_grid, container, false);
    }

    @Override
    public void onViewCreated(@NonNull final View view,
                              @Nullable final Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        refreshLayout = view.findViewById(R.id.shorts_grid_refresh);
        loadingView = view.findViewById(R.id.shorts_grid_loading);
        emptyView = view.findViewById(R.id.shorts_grid_empty);

        final RecyclerView grid = view.findViewById(R.id.shorts_grid);
        final int widthDp = getResources().getConfiguration().screenWidthDp;
        grid.setLayoutManager(new GridLayoutManager(requireContext(),
                Math.max(2, widthDp / 180)));
        adapter = new ShortsCardAdapter(0);
        grid.setAdapter(adapter);

        refreshLayout.setOnRefreshListener(() -> load(true));
        loadedServiceId = -1;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (loadedServiceId != ServiceHelper.getSelectedServiceId(requireContext())) {
            load(false);
        }
    }

    @Override
    public void onDestroyView() {
        if (disposable != null) {
            disposable.dispose();
            disposable = null;
        }
        adapter = null;
        refreshLayout = null;
        loadingView = null;
        emptyView = null;
        super.onDestroyView();
    }

    private void load(final boolean forceLoad) {
        if (adapter == null) {
            return;
        }
        if (disposable != null) {
            disposable.dispose();
        }
        loadedServiceId = ServiceHelper.getSelectedServiceId(requireContext());
        if (emptyView != null) {
            emptyView.setVisibility(View.GONE);
        }
        if (adapter.isEmpty() && loadingView != null) {
            loadingView.setVisibility(View.VISIBLE);
        }
        disposable = ShortsFeedLoader.load(requireContext(), loadedServiceId, null, forceLoad)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(shorts -> {
                    showLoaded();
                    if (adapter != null) {
                        adapter.setItems(shorts);
                    }
                    if (emptyView != null) {
                        emptyView.setVisibility(shorts.isEmpty() ? View.VISIBLE : View.GONE);
                    }
                }, throwable -> {
                    Log.w(TAG, "Could not load the Shorts", throwable);
                    showLoaded();
                    if (emptyView != null && adapter != null && adapter.isEmpty()) {
                        emptyView.setVisibility(View.VISIBLE);
                    }
                    loadedServiceId = -1;
                });
    }

    private void showLoaded() {
        if (loadingView != null) {
            loadingView.setVisibility(View.GONE);
        }
        if (refreshLayout != null) {
            refreshLayout.setRefreshing(false);
        }
    }
}
