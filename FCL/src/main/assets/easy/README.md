# FCL-Easy 预置包目录

本目录在源码仓库中只保留这份说明。应用内置的游戏预置内容都由本地生成，不进入 GitHub 仓库。

## 文件说明

| 文件 | 说明 | 是否入库 |
| --- | --- | --- |
| `preset.zip` | 首次启动时解压到游戏目录的预置内容（版本、库、模组、配置等） | 否 |
| `preset-manifest.json` | 与 `preset.zip` 同时生成的构建元数据 | 否 |

`preset.zip` 体积约 174 MB，包含 Minecraft 原版文件、Fabric 库以及第三方模组、资源包、光影等第三方内容。它只在本机生成并随 APK 分发；仓库根目录的 `.gitignore` 已排除这两个文件，仍有本目录说明保留在仓库中。

## 如何生成

在仓库根目录执行：

```bash
# 用环境变量指定本机游戏目录（推荐）
FCL_MINECRAFT_DIR=/path/to/.minecraft python3 scripts/make-preset.py

# 或显式传入 --src / --out
python3 scripts/make-preset.py --src /path/to/.minecraft --out FCL/src/main/assets/easy/preset.zip
```

要求：

- 游戏目录中必须存在 `versions/fabric-loader-0.20.1-1.21.11` 实例，以及对应的 `libraries/` 与 `versions/1.21.11/` 文件。
- `presetVersion` 从 `FCL/src/main/java/com/tungsten/fcl/easy/EasyContract.kt` 的 `PRESET_VERSION` 读取；修改预置内容后需同步递增该常量，应用才会在升级时重新解压。
- 生成器只按白名单收集文件，不会带入存档、日志、小地图/航点数据、命令历史或账户文件；`config/` 下的 mod 配置（含 `config/xaero`）会随包。
- 生成后可以直接构建 APK；**不要把 `preset.zip` / `preset-manifest.json` 加入 Git**。

## 为什么不入库

预置包包含 Minecraft 游戏文件与第三方 mod（各有其许可证），且体积远大于源码；公开源码仓库不应分发这些第三方内容。缺少 `preset.zip` 时，APK 仍可编译，但首次启动无法完成准备并在应用内提示失败，因此发布前必须在本地生成。
