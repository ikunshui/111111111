package com.winlator;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.contentdialog.ContentDialog;
import com.winlator.contentdialog.StorageInfoDialog;
import com.winlator.core.AppUtils;
import com.winlator.core.PreloaderDialog;
import com.winlator.core.WineInfo;
import com.winlator.xenvironment.RootFS;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class ContainersFragment extends Fragment {
    private RecyclerView recyclerView;
    private TextView emptyTextView;
    private ContainerManager manager;
    private PreloaderDialog preloaderDialog;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
        preloaderDialog = new PreloaderDialog(getActivity());
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        manager = new ContainerManager(getContext());
        loadContainersList();
        ((AppCompatActivity)getActivity()).getSupportActionBar().setTitle(R.string.containers);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View rootView = inflater.inflate(R.layout.containers_fragment, container, false);
        recyclerView = rootView.findViewById(R.id.RecyclerView);
        Context context = recyclerView.getContext();
        emptyTextView = rootView.findViewById(R.id.TVEmptyText);
        recyclerView.setLayoutManager(new LinearLayoutManager(context));
        return rootView;
    }

    private void loadContainersList() {
        ArrayList<Container> containers = manager.getContainers();
        recyclerView.setAdapter(new ContainersAdapter(containers));
        emptyTextView.setVisibility(containers.isEmpty() ? View.VISIBLE : View.GONE);
        updateStatusCard();
    }

    /**
     * 主页状态卡片：RootFS 是否就绪、容器数量、可用空间。只读取现有数据，不改任何业务逻辑。
     */
    private void updateStatusCard() {
        View rootView = getView();
        if (rootView == null || getContext() == null) return;

        Context context = requireContext();
        boolean ready = RootFS.find(context).isValid();
        int containerCount = manager.getContainers().size();

        long availableBytes = 0;
        try {
            File storage = Environment.getExternalStorageDirectory();
            if (storage != null && storage.exists()) {
                StatFs statFs = new StatFs(storage.getPath());
                availableBytes = statFs.getAvailableBytes();
            }
        }
        catch (Throwable ignored) {
            availableBytes = 0;
        }

        ImageView statusIcon = rootView.findViewById(R.id.IVStatusIcon);
        TextView statusTitle = rootView.findViewById(R.id.TVStatusTitle);
        TextView statusDesc = rootView.findViewById(R.id.TVStatusDesc);
        TextView statusContainers = rootView.findViewById(R.id.TVStatusContainers);
        TextView statusSpace = rootView.findViewById(R.id.TVStatusSpace);
        TextView statusSystem = rootView.findViewById(R.id.TVStatusSystem);

        int statusColorAttr = ready ? com.google.android.material.R.attr.colorPrimary
            : com.google.android.material.R.attr.colorError;
        statusIcon.setImageResource(ready ? R.drawable.ic_m3_ready : R.drawable.ic_m3_warning);
        statusIcon.setImageTintList(ColorStateList.valueOf(AppUtils.getThemeColor(context, statusColorAttr)));
        statusTitle.setText(ready ? R.string.status_ready : R.string.status_not_ready);
        statusDesc.setText(ready ? R.string.status_ready_desc : R.string.status_not_ready_desc);

        statusContainers.setText(String.valueOf(containerCount));
        statusSpace.setText(Formatter.formatShortFileSize(context, availableBytes));
        statusSystem.setText(ready ? R.string.status_installed : R.string.status_missing);
    }

    @Override
    public void onCreateOptionsMenu(Menu menu, MenuInflater menuInflater) {
        menuInflater.inflate(R.menu.containers_menu, menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem menuItem) {
        if (menuItem.getItemId() == R.id.menu_item_add) {
            if (!RootFS.find(getContext()).isValid()) return false;
            FragmentManager fragmentManager = getParentFragmentManager();
            fragmentManager.beginTransaction()
                .addToBackStack(null)
                .replace(R.id.FLFragmentContainer, new ContainerQuickSetupFragment())
                .commit();
            return true;
        }
        else return super.onOptionsItemSelected(menuItem);
    }

    private class ContainersAdapter extends RecyclerView.Adapter<ContainersAdapter.ViewHolder> {
        private final List<Container> data;

        private class ViewHolder extends RecyclerView.ViewHolder {
            private final ImageView runButton;
            private final ImageView menuButton;
            private final ImageView imageView;
            private final TextView title;
            private final TextView subtitle;

            private ViewHolder(View view) {
                super(view);
                this.imageView = view.findViewById(R.id.ImageView);
                this.title = view.findViewById(R.id.TVTitle);
                this.subtitle = view.findViewById(R.id.TVSubtitle);
                this.runButton = view.findViewById(R.id.BTRun);
                this.menuButton = view.findViewById(R.id.BTMenu);
            }
        }

        public ContainersAdapter(List<Container> data) {
            this.data = data;
        }

        @Override
        public final ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            return new ViewHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.container_list_item, parent, false));
        }

        @Override
        public void onBindViewHolder(final ViewHolder holder, int position) {
            final Container item = data.get(position);
            holder.imageView.setImageResource(R.drawable.ic_m3_containers);
            holder.title.setText(item.getName());
            String wineName = WineInfo.fromIdentifier(holder.itemView.getContext(), item.getWineVersion()).toString();
            holder.subtitle.setText(wineName + " · " + item.getScreenSize());
            holder.itemView.setOnClickListener((view) -> {
                Activity activity = getActivity();
                if (activity instanceof MainActivity) {
                    ((MainActivity)activity).showFragment(new ContainerDetailFragment(item.id));
                }
            });
            holder.runButton.setOnClickListener((view) -> runContainer(item));
            holder.menuButton.setOnClickListener((view) -> showListItemMenu(view, item));
        }

        @Override
        public final int getItemCount() {
            return data.size();
        }

        private void showListItemMenu(View anchorView, Container container) {
            MainActivity activity = (MainActivity)getActivity();
            PopupMenu listItemMenu = new PopupMenu(activity, anchorView);
            listItemMenu.inflate(R.menu.container_popup_menu);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) listItemMenu.setForceShowIcon(true);

            listItemMenu.setOnMenuItemClickListener((menuItem) -> {
                switch (menuItem.getItemId()) {
                    case R.id.menu_item_file_manager:
                        activity.showFragment(new ContainerFileManagerFragment(container.id));
                        break;
                    case R.id.menu_item_edit:
                        activity.showFragment(new ContainerDetailFragment(container.id));
                        break;
                    case R.id.menu_item_ai_diagnosis: {
                        Intent aiIntent = new Intent(activity, com.winlator.ai.AiDiagnosisActivity.class);
                        aiIntent.putExtra("container_id", container.id);
                        activity.startActivity(aiIntent);
                        break;
                    }
                    case R.id.menu_item_duplicate:
                        ContentDialog.confirm(getContext(), R.string.do_you_want_to_duplicate_this_container, () -> {
                            preloaderDialog.show(R.string.duplicating_container);
                            manager.duplicateContainerAsync(container, () -> {
                                preloaderDialog.close();
                                loadContainersList();
                            });
                        });
                        break;
                    case R.id.menu_item_remove:
                        ContentDialog.confirm(getContext(), R.string.do_you_want_to_remove_this_container, () -> {
                            preloaderDialog.show(R.string.removing_container);
                            manager.removeContainerAsync(container, () -> {
                                preloaderDialog.close();
                                loadContainersList();
                            });
                        });
                        break;
                    case R.id.menu_item_info:
                        (new StorageInfoDialog(activity, container)).show();
                        break;
                }
                return true;
            });
            listItemMenu.show();
        }

        private void runContainer(Container container) {
            Activity activity = getActivity();
            Intent intent = new Intent(activity, XServerDisplayActivity.class);
            intent.putExtra("container_id", container.id);
            activity.startActivity(intent);
        }
    }
}
