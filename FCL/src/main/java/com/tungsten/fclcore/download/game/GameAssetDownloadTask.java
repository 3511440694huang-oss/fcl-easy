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
package com.tungsten.fclcore.download.game;

import com.google.gson.JsonParseException;
import com.tungsten.fclcore.download.AbstractDependencyManager;
import com.tungsten.fclcore.game.AssetIndex;
import com.tungsten.fclcore.game.AssetIndexInfo;
import com.tungsten.fclcore.game.AssetObject;
import com.tungsten.fclcore.game.Version;
import com.tungsten.fclcore.task.FileDownloadTask;
import com.tungsten.fclcore.task.Task;
import com.tungsten.fclcore.util.Logging;
import com.tungsten.fclcore.util.gson.JsonUtils;
import com.tungsten.fclcore.util.io.FileUtils;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.logging.Level;

public final class GameAssetDownloadTask extends Task<Void> {
    
    private final AbstractDependencyManager dependencyManager;
    private final Version version;
    private final AssetIndexInfo assetIndexInfo;
    private final Path assetIndexFile;
    private final boolean integrityCheck;
    private final List<Task<?>> dependents = new ArrayList<>(1);
    private final List<Task<?>> dependencies = new ArrayList<>();

    /**
     * Constructor.
     *
     * @param dependencyManager the dependency manager that can provides {@link com.tungsten.fclcore.game.GameRepository}
     * @param version the game version
     */
    public GameAssetDownloadTask(AbstractDependencyManager dependencyManager, Version version, boolean forceDownloadingIndex, boolean integrityCheck) {
        this.dependencyManager = dependencyManager;
        this.version = version.resolve(dependencyManager.getGameRepository());
        this.assetIndexInfo = this.version.getAssetIndex();
        this.assetIndexFile = dependencyManager.getGameRepository().getIndexFile(version.getId(), assetIndexInfo.getId());
        this.integrityCheck = integrityCheck;

        setStage("fcl.install.assets");
        dependents.add(new GameAssetIndexDownloadTask(dependencyManager, this.version, forceDownloadingIndex));
    }

    @Override
    public Collection<Task<?>> getDependents() {
        return dependents;
    }

    @Override
    public Collection<Task<?>> getDependencies() {
        return dependencies;
    }

    @Override
    public void execute() throws Exception {
        AssetIndex index;
        try {
            index = JsonUtils.fromNonNullJson(FileUtils.readText(assetIndexFile), AssetIndex.class);
        } catch (IOException | JsonParseException e) {
            throw new GameAssetIndexDownloadTask.GameAssetIndexMalformedException();
        }

        // Easy 定制版 v1.13: 启动检查只做最低成本的完整性判断，避免每次异常退出后对
        // 435MB 原版资源全量 SHA-1（真机实测约 4 秒）。资源对象是只读的，游戏/启动器
        // 不会改写它们；真正会损坏的场景是下载或解压中断，此时长度必然与索引不符，
        // 按长度重下即可（下载任务本身仍带 SHA-1 校验）。索引未给长度的条目保留 SHA-1 兜底。
        long startNanos = System.nanoTime();
        boolean hashFallback = false;
        int progress = 0;
        for (AssetObject assetObject : index.getObjects().values()) {
            if (isCancelled())
                throw new InterruptedException();

            Path file = dependencyManager.getGameRepository().getAssetObject(version.getId(), assetIndexInfo.getId(), assetObject);
            boolean download = !Files.isRegularFile(file);
            try {
                if (!download && integrityCheck) {
                    long expectedSize = assetObject.getSize();
                    if (expectedSize > 0) {
                        if (Files.size(file) != expectedSize)
                            download = true;
                    } else {
                        hashFallback = true;
                        if (!assetObject.validateChecksum(file, true))
                            download = true;
                    }
                }
            } catch (IOException e) {
                // 读不到长度/哈希时按缺失处理：重新下载比带着坏文件启动安全。
                download = true;
                Logging.LOG.log(Level.WARNING, "Unable to verify asset " + file, e);
            }
            if (download) {
                List<URL> urls = dependencyManager.getDownloadProvider().getAssetObjectCandidates(assetObject.getLocation());

                FileDownloadTask task = new FileDownloadTask(urls, file.toFile(), new FileDownloadTask.IntegrityCheck("SHA-1", assetObject.getHash()));
                task.setName(assetObject.getHash());
                // v1.13：首次补齐 445MB 资源时也不再复制进应用私有缓存（复制要额外写
                // 一份 445MB 并长期占双份空间）。下载完整性仍由 IntegrityCheck 的 SHA-1 保证。
                task.setCaching(false);
                dependencies.add(task.withCounter("fcl.install.assets"));
            }
            // Easy 定制版 v1.13: 不再把原版资源复制到应用私有缓存（每个资源一次
            // tryCacheFile，首次启动要额外拷贝 445MB 并长期占双份空间）。资源已经在
            // 游戏目录里，缓存副本既不会被游戏读取，也不参与启动。

            updateProgress(++progress, index.getObjects().size());
        }
        Logging.LOG.info("Assets check: " + index.getObjects().size() + " objects, "
                + (System.nanoTime() - startNanos) / 1_000_000 + "ms, integrityCheck="
                + integrityCheck + ", hashFallback=" + hashFallback);

        if (!dependencies.isEmpty()) {
            getProperties().put("total", dependencies.size());
            notifyPropertiesChanged();
        }
    }

    public static final boolean DOWNLOAD_INDEX_FORCIBLY = true;
    public static final boolean DOWNLOAD_INDEX_IF_NECESSARY = false;
}
