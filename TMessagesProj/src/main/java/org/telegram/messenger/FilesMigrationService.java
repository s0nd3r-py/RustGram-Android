package org.telegram.messenger;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.StickerImageView;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper;
import uz.unnarsx.cherrygram.core.PermissionsUtils;

@RequiresApi(api = Build.VERSION_CODES.R)
public class FilesMigrationService extends Service {

    public static boolean hasOldFolder;
    public static boolean isRunning;
    public static FilesMigrationBottomSheet filesMigrationBottomSheet;
    private int totalFilesCount;
    private int movedFilesCount;
    private static boolean wasShown = false;

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public static void start() {
        Intent intent = new Intent(ApplicationLoader.applicationContext, FilesMigrationService.class);
        ApplicationLoader.applicationContext.startService(intent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationsController.checkOtherNotificationsChannel();
        Notification.Builder notificationBuilder = new Notification.Builder(this, NotificationsController.OTHER_NOTIFICATIONS_CHANNEL)
                .setContentTitle(LocaleController.getString(R.string.MigratingFiles))
                .setAutoCancel(false);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            notificationBuilder.setSmallIcon(CGResourcesHelper.getNotificationSmallIcon().toIcon(this));
        } else {
            notificationBuilder.setSmallIcon(CGResourcesHelper.INSTANCE.getProperNotificationIcon());
        }
        Notification notification = notificationBuilder.build();

        isRunning = true;
        new Thread() {
            @Override
            public void run() {
                migrateOldFolder();
                AndroidUtilities.runOnUIThread(() -> {
                    isRunning = false;
                    stopForeground(true);
                    stopSelf();
                });
            }
        }.start();
        try {
            startForeground(301, notification);
        } catch (Throwable e) {
            // ForegroundServiceStartNotAllowedException, e.g. when the dataSync time limit is exhausted
            FileLog.e(e);
        }

        return super.onStartCommand(intent, flags, startId);
    }

    public void migrateOldFolder() {
        File path = Environment.getExternalStorageDirectory();
        if (Build.VERSION.SDK_INT >= 19 && !TextUtils.isEmpty(SharedConfig.storageCacheDir)) {
            ArrayList<File> dirs = AndroidUtilities.getRootDirs();
            if (dirs != null) {
                for (int a = 0, N = dirs.size(); a < N; a++) {
                    File dir = dirs.get(a);
                    if (dir.getAbsolutePath().startsWith(SharedConfig.storageCacheDir)) {
                        path = dir;
                        break;
                    }
                }
            }
        }

        File newPath = ApplicationLoader.applicationContext.getExternalFilesDir(null);
        File telegramPath = new File(newPath, "Telegram");
        File oldPath = new File(path, "Telegram");

        totalFilesCount = getFilesCount(oldPath);
        movedFilesCount = 0;

        long moveStart = System.currentTimeMillis();
        SharedPreferences sharedPreferences = ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
        FileMigrationStage1.Result result = FileMigrationStage1.migrate(oldPath, telegramPath,
                new FileMigrationStage1.Listener() {
                    @Override
                    public void onFileMoved() {
                        movedFilesCount++;
                        updateProgress();
                    }

                    @Override
                    public void onError(Exception error) {
                        FileLog.e(error, false);
                    }
                }, (source, target) -> {
                    Files.move(source, target);
                    if (!Files.notExists(source, LinkOption.NOFOLLOW_LINKS)
                            || !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("File move could not be confirmed: " + source);
                    }
                }, () -> sharedPreferences.edit().putBoolean("migration_to_scoped_storage_finished", true).apply());
        long dt = System.currentTimeMillis() - moveStart;

        FileLog.d("move time = " + dt);
    }

    private int getFilesCount(File source) {
        if (!source.exists()) {
            return 0;
        }
        int count = 0;
        File[] fileList = source.listFiles();
        if (fileList != null) {
            for (int i = 0; i < fileList.length; i++) {
                if (fileList[i].isDirectory()) {
                    count += getFilesCount(fileList[i]);
                } else {
                    count++;
                }
            }
        }
        return count;
    }

    long lastUpdateTime;
    private void updateProgress() {
        long time = System.currentTimeMillis();
        if (time - lastUpdateTime > 200 || movedFilesCount >= totalFilesCount - 1) {
            lastUpdateTime = time;
            int currentCount = movedFilesCount;
            AndroidUtilities.runOnUIThread(() -> {
                Notification.Builder notificationBuilder = new Notification.Builder(FilesMigrationService.this, NotificationsController.OTHER_NOTIFICATIONS_CHANNEL)
                        .setContentTitle(LocaleController.getString(R.string.MigratingFiles))
                        .setContentText(String.format("%s/%s", currentCount, totalFilesCount))
                        .setAutoCancel(false)
                        .setProgress(totalFilesCount, currentCount, false);
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                    notificationBuilder.setSmallIcon(CGResourcesHelper.getNotificationSmallIcon().toIcon(FilesMigrationService.this));
                } else {
                    notificationBuilder.setSmallIcon(CGResourcesHelper.INSTANCE.getProperNotificationIcon());
                }
                NotificationManager mNotificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                mNotificationManager.notify(301, notificationBuilder.build());
            });
        }
    }

    public static void checkBottomSheet(BaseFragment fragment) {
        SharedPreferences sharedPreferences = ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
        if (!Environment.isExternalStorageLegacy() || sharedPreferences.getBoolean("migration_to_scoped_storage_finished", false) || sharedPreferences.getInt("migration_to_scoped_storage_count", 0) >= 5 || wasShown || filesMigrationBottomSheet != null || isRunning) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            File path = Environment.getExternalStorageDirectory();
            if (!TextUtils.isEmpty(SharedConfig.storageCacheDir)) {
                ArrayList<File> dirs = AndroidUtilities.getRootDirs();
                if (dirs != null) {
                    for (int a = 0, N = dirs.size(); a < N; a++) {
                        File dir = dirs.get(a);
                        if (dir.getAbsolutePath().startsWith(SharedConfig.storageCacheDir)) {
                            path = dir;
                            break;
                        }
                    }
                }
            }
            File oldDirectory = new File(path, "Telegram");
            hasOldFolder = oldDirectory.exists();
        }
        if (hasOldFolder) {
            filesMigrationBottomSheet = new FilesMigrationBottomSheet(fragment);
            filesMigrationBottomSheet.show();
            wasShown = true;
            sharedPreferences.edit().putInt("migration_to_scoped_storage_count", sharedPreferences.getInt("migration_to_scoped_storage_count", 0) + 1).apply();
        } else {
            sharedPreferences.edit().putBoolean("migration_to_scoped_storage_finished", true).apply();
        }
    }

    public static class FilesMigrationBottomSheet extends BottomSheet {

        BaseFragment fragment;

        @Override
        protected boolean canDismissWithSwipe() {
            return false;
        }

        @Override
        protected boolean canDismissWithTouchOutside() {
            return false;
        }

        public FilesMigrationBottomSheet(BaseFragment fragment) {
            super(fragment.getParentActivity(), false);
            this.fragment = fragment;
            setCanceledOnTouchOutside(false);
            Context context = fragment.getParentActivity();
            LinearLayout linearLayout = new LinearLayout(context);
            linearLayout.setOrientation(LinearLayout.VERTICAL);

            StickerImageView imageView = new StickerImageView(context, currentAccount);
            imageView.setStickerNum(7);
            imageView.getImageReceiver().setAutoRepeat(1);
            linearLayout.addView(imageView, LayoutHelper.createLinear(144, 144, Gravity.CENTER_HORIZONTAL, 0, 16, 0, 0));

            TextView title = new TextView(context);
            title.setGravity(Gravity.START);
            ThemeBind.textColor(title, Theme.key_dialogTextBlack);
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
            title.setTypeface(AndroidUtilities.bold());
            title.setText(LocaleController.getString(R.string.MigrateOldFolderTitle));
            linearLayout.addView(title, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 21, 30, 21, 0));

            TextView description = new TextView(context);
            description.setGravity(Gravity.START);
            description.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            ThemeBind.textColor(description, Theme.key_dialogTextBlack);
            description.setText(AndroidUtilities.replaceTags(LocaleController.getString(R.string.MigrateOldFolderDescription)));
            linearLayout.addView(description, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 21, 15, 21, 16));


            TextView buttonTextView = new TextView(context);
            buttonTextView.setPadding(AndroidUtilities.dp(34), 0, AndroidUtilities.dp(34), 0);
            buttonTextView.setGravity(Gravity.CENTER);
            buttonTextView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            buttonTextView.setTypeface(AndroidUtilities.bold());
            buttonTextView.setText(LocaleController.getString(R.string.MigrateOldFolderButton));

            ThemeBind.textColor(buttonTextView, Theme.key_featuredStickers_buttonText);
            buttonTextView.setBackground(Theme.AdaptiveRipple.filledRectByKey(Theme.key_featuredStickers_addButton, 6));

            linearLayout.addView(buttonTextView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 48, 0, 16, 15, 16, 16));

            buttonTextView.setOnClickListener(view -> {
                migrateOldFolder();
            });

            ScrollView scrollView = new ScrollView(context);
            scrollView.addView(linearLayout);
            setCustomView(scrollView);
        }

        public void migrateOldFolder() {
            Activity activity = fragment.getParentActivity();
            boolean canWrite = activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            boolean canRead = PermissionsUtils.isStoragePermissionGranted();

            if (!canRead || !canWrite) {
                ArrayList<String> permissions = new ArrayList<>();
                if (!canRead) {
                    PermissionsUtils.requestStoragePermission(activity);
                }
                if (!canWrite) {
                    permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
                }
                String[] string = new String[permissions.size()];
                activity.requestPermissions(permissions.toArray(string), 4);
                return;
            }
            start();
            dismiss();
        }

        @Override
        public void dismiss() {
            super.dismiss();
            filesMigrationBottomSheet = null;
        }
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        // dataSync time limit is exhausted (6 hours a day in background since Android 15), the service must stop now
        FileLog.d("FilesMigrationService timeout, type = " + fgsType);
        try {
            stopForeground(true);
        } catch (Throwable ignore) {}
        stopSelf();
    }
}

/** Pure Java tree-move logic kept alongside the Android service for host tests. */
final class FileMigrationStage1 {

    interface MoveAction {
        void move(Path source, Path target) throws IOException;
    }

    interface Listener {
        void onFileMoved();
        void onError(Exception error);
    }

    static final class Result {
        final boolean successful;
        final int movedFiles;

        Result(boolean successful, int movedFiles) {
            this.successful = successful;
            this.movedFiles = movedFiles;
        }
    }

    private FileMigrationStage1() {
    }

    static Result migrate(File source, File target, Listener listener, MoveAction moveAction, Runnable onSuccess) {
        if (!source.exists()) {
            onSuccess.run();
            return new Result(true, 0);
        }
        if (!source.canRead() || !source.canWrite()) {
            return new Result(false, 0);
        }
        if (target.exists() ? !target.isDirectory() : !target.mkdir()) {
            return new Result(false, 0);
        }

        List<Path> sourceDirectories = new ArrayList<>();
        int[] movedFiles = new int[1];
        boolean successful = moveContents(source, target, sourceDirectories, listener, moveAction, movedFiles);
        if (!successful) {
            return new Result(false, movedFiles[0]);
        }

        // Retain every source directory after any partial failure. Once all
        // contents moved successfully, delete empty source directories deepest
        // first; retries therefore need only process the remaining source tree.
        for (int i = sourceDirectories.size() - 1; i >= 0; i--) {
            try {
                Files.delete(sourceDirectories.get(i));
            } catch (Exception error) {
                listener.onError(error);
                return new Result(false, movedFiles[0]);
            }
        }
        onSuccess.run();
        return new Result(true, movedFiles[0]);
    }

    private static boolean moveContents(File source, File target, List<Path> sourceDirectories,
            Listener listener, MoveAction moveAction, int[] movedFiles) {
        if (!source.isDirectory() || (target.exists() ? !target.isDirectory() : !target.mkdir())) {
            return false;
        }
        sourceDirectories.add(source.toPath());
        boolean successful = true;
        try (Stream<Path> files = Files.list(source.toPath())) {
            for (Path path : (Iterable<Path>) files::iterator) {
                File destination = new File(target, path.getFileName().toString());
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    successful &= moveContents(path.toFile(), destination, sourceDirectories, listener, moveAction, movedFiles);
                } else {
                    try {
                        // MoveAction returns only after source absence and target
                        // presence were verified by the service's Files.move.
                        moveAction.move(path, destination.toPath());
                        movedFiles[0]++;
                        listener.onFileMoved();
                    } catch (Exception error) {
                        listener.onError(error);
                        successful = false;
                    }
                }
            }
        } catch (Exception error) {
            listener.onError(error);
            successful = false;
        }
        return successful;
    }
}
