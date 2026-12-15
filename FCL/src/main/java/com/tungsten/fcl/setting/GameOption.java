/*
 * Hello Minecraft! Launcher
 * Copyright (C) 2020  huangyuhui <huanghongxun2008@126.com> and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tungsten.fcl.setting;

import android.os.Build;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tungsten.fclcore.util.Logging;
import com.tungsten.fclcore.util.io.FileUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.logging.Level;

/**
 * From PojavLauncher
 */
@SuppressWarnings("ALL")
public class GameOption {

    private final String optionPath;
    // 键值对按实例隔离：不同游戏目录（版本隔离）的 options.txt 互不污染
    private final LinkedHashMap<String, String> parameterMap = new LinkedHashMap<>();
    private static final ArrayList<WeakReference<GameOptionListener>> optionListeners = new ArrayList<>();
    private FileObserver fileObserver;
    /** v1.13：上一次完整读入/写出的 options.txt 文本，内容未变时 save() 直接跳过。 */
    private String lastLoadedContent;
    /** 读到了游戏写文件的中间态（半行/空文件）时，稍后重试，最多 5 次。 */
    private int retryCount;
    private boolean hasLoaded;
    private final Handler retryHandler = new Handler(Looper.getMainLooper());

    public GameOption(String gameDir) {
        this.optionPath = gameDir + "/options.txt";
        load(optionPath);
    }

    public interface GameOptionListener {
        void onOptionChanged(boolean manually);
    }

    private void load(@NonNull String path) {
        synchronized(this) {
            File optionFile = new File(path);
            if (!optionFile.exists()) {
                try {
                    optionFile.createNewFile();
                } catch (IOException e) {
                    e.printStackTrace();
                }
            }

            // v1.13：先解析到局部 LinkedHashMap，再决定是否替换。游戏写 options.txt 时
            // FileObserver 可能读到半行（日志里的 toggleAt/k）或刚截断的空文件；这时
            // 必须保留旧 map 并稍后重试，绝不能把缺键的半份数据固化，否则后续 save()
            // 会把缺失的设置项永久写回。
            LinkedHashMap<String, String> parsed = new LinkedHashMap<>();
            boolean incomplete = false;
            try (BufferedReader reader = new BufferedReader(new FileReader(optionFile))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int firstColonIndex = line.indexOf(':');
                    if (firstColonIndex < 0) {
                        if (!line.trim().isEmpty()) {
                            Logging.LOG.log(Level.FINE, "No colon on line \"" + line + "\", retry later");
                            incomplete = true;
                        }
                        continue;
                    }
                    parsed.put(line.substring(0, firstColonIndex), line.substring(firstColonIndex + 1));
                }
            } catch (IOException e) {
                Logging.LOG.log(Level.WARNING, "Could not load options.txt", e);
                incomplete = true;
            }
            if (incomplete || (parsed.isEmpty() && hasLoaded && !parameterMap.isEmpty())) {
                // 保留旧数据，延迟重试（最多 5 次，避免内容真的损坏时无限重试）
                if (retryCount < 5) {
                    retryCount++;
                    retryHandler.postDelayed(() -> load(path), 200L);
                }
                return;
            }
            retryCount = 0;
            hasLoaded = true;
            parameterMap.clear();
            parameterMap.putAll(parsed);
            lastLoadedContent = serialize(parameterMap);
        }
    }

    private static String serialize(HashMap<String, String> map) {
        StringBuilder result = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : map.entrySet())
            result.append(e.getKey()).append(':').append(e.getValue()).append('\n');
        return result.toString();
    }

    public synchronized void set(String key, String value) {
        parameterMap.put(key, value);
    }

    /** Set an array of String, instead of a simple value. Not supported on all options */
    public synchronized void set(String key, List<String> values) {
        parameterMap.put(key, values.toString());
    }

    @Nullable
    public synchronized String get(String key) {
        return parameterMap.get(key);
    }

    /** @return A list of values from an array stored as a string */
    public synchronized List<String> getAsList(String key) {
        String value = get(key);

        // Fallback if the value doesn't exist
        if (value == null) return new ArrayList<>();

        // Remove the edges
        value = value.replace("[", "").replace("]", "");
        if (value.isEmpty())
            return new ArrayList<>();

        return Arrays.asList(value.split(","));
    }

    public void save() {
        synchronized(this) {
            String content = serialize(parameterMap);
            File optionFile = new File(optionPath);
            // v1.13：内容与上次完整读写一致就不落盘（LauncherHelper 每次启动会 new 一个
            // GameOption 再 save，内容是重复的）。
            if (content.equals(lastLoadedContent) && optionFile.isFile()) {
                return;
            }
            try {
                if (fileObserver != null) {
                    fileObserver.stopWatching();
                }
                File temporary = new File(optionFile.getParentFile(), optionFile.getName() + ".tmp");
                try {
                    FileUtils.writeText(temporary, content);
                    if (!temporary.renameTo(optionFile)) {
                        // 个别 FUSE 上 renameTo 失败：先留一份 .bak 再覆盖写，避免半写丢配置。
                        try {
                            if (optionFile.isFile()) {
                                File bak = new File(optionFile.getParentFile(), optionFile.getName() + ".bak");
                                FileUtils.copyFile(optionFile, bak);
                            }
                        } catch (IOException ignored) {
                        }
                        FileUtils.writeText(optionFile, content);
                        temporary.delete();
                    }
                    lastLoadedContent = content;
                } catch (IOException e) {
                    temporary.delete();
                    throw e;
                }
            } catch (IOException e) {
                Logging.LOG.log(Level.WARNING, "Could not save options.txt", e);
            } finally {
                if (fileObserver != null) {
                    fileObserver.startWatching();
                }
            }
        }
    }

    /** @return The stored Minecraft GUI scale, also auto-computed if on auto-mode or improper setting */
    public int getGuiScale(int width, int height, int iscale) {
        String str = get("guiScale");
        int guiScale;
        try {
            guiScale = (str == null ? 4 : Integer.parseInt(str));
        } catch (NumberFormatException ignore) {
            guiScale = 4;
        }
        int scale = Math.max(Math.min(width / 320, height / 240), 1);
        if (scale < guiScale || guiScale == 0) {
            guiScale = scale;
        }

//        String lang = get("lang");
//        boolean isUnicode = lang != null && (lang.equals("zh_CN") || lang.equals("zh_cn"));
//        if (isUnicode && guiScale % 2 != 0 && guiScale != 1) {
//            --guiScale;
//        }

        return guiScale + iscale;
    }

    /** Add a file observer to reload options on file change
     * Listeners get notified of the change */
    private void setupFileObserver() {
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) {
            fileObserver = new FileObserver(new File(optionPath), FileObserver.MODIFY) {
                @Override
                public void onEvent(int i, @Nullable String s) {
                    load(optionPath);
                    notifyListeners();
                }
            };
        } else {
            fileObserver = new FileObserver(optionPath, FileObserver.MODIFY) {
                @Override
                public void onEvent(int i, @Nullable String s) {
                    load(optionPath);
                    notifyListeners();
                }
            };
        }

        fileObserver.startWatching();
    }

    /** Notify the option listeners */
    public void notifyListeners() {
        // 快照遍历，避免与注册/注销并发修改；顺手清掉已被 GC 的弱引用
        ArrayList<GameOptionListener> snapshot = new ArrayList<>();
        synchronized (optionListeners) {
            Iterator<WeakReference<GameOptionListener>> it = optionListeners.iterator();
            while (it.hasNext()) {
                WeakReference<GameOptionListener> ref = it.next();
                GameOptionListener listener = ref.get();
                if (listener == null) {
                    it.remove();
                } else {
                    snapshot.add(listener);
                }
            }
        }
        for (GameOptionListener listener : snapshot) {
            listener.onOptionChanged(false);
        }
    }

    /** Add an option listener, notice how we don't have a reference to it */
    public void addGameOptionListener(GameOptionListener listener) {
        synchronized (optionListeners) {
            optionListeners.add(new WeakReference<>(listener));
        }
        // 监听文件变更是为监听者服务的，注册时才启动，避免一次性实例遗留观察者
        if (fileObserver == null) {
            setupFileObserver();
        }
    }

    /** Remove a listener from existence, or at least, its reference here */
    public void removeGameOptionListener(GameOptionListener listener) {
        synchronized (optionListeners) {
            for(WeakReference<GameOptionListener> optionListener : optionListeners) {
                if(optionListener.get() == null) continue;
                if(optionListener.get() == listener) {
                    optionListeners.remove(optionListener);
                    return;
                }
            }
        }
    }

}
