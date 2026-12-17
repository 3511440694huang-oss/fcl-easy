#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
FCL-Easy 预置包生成器。

从本机游戏目录里挑出「首次打开就必须有」的文件，打成
FCL/src/main/assets/easy/preset.zip，随 APK 一起分发。

重要：产物包含 Minecraft 原版文件以及第三方 mod / 资源包 / 光影等第三方内容，
      只用于本机生成和随 APK 分发，**不要提交到公开源码仓库**；仓库根目录的
      .gitignore 已排除 preset.zip 与 preset-manifest.json。

设计要点：
  1. 白名单模式：只打明确列出的东西，默认什么都不带。
  2. 绝不带用户私有数据：saves / logs / 小地图数据 / 账号文件一概排除。
  3. 不带 assets/objects（约 430MB 原版资源）：那部分首次启动由 FCL 自己按
     下载源补全，放进 APK 会让安装包过大。
  4. 可重复执行：每次重建都会先清空输出文件。

用法（仓库根目录）：
    python3 scripts/make-preset.py [--src <游戏目录>] [--out <输出 zip>] [--no-fabric-cache]

默认游戏目录取自环境变量 FCL_MINECRAFT_DIR（未设置时为 Android 上 FCL 的共享目录），
默认输出到本仓库的 FCL/src/main/assets/easy/preset.zip。
"""

import argparse
import json
import os
import re
import sys
import tempfile
import time
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent

# 默认游戏目录：优先环境变量 FCL_MINECRAFT_DIR，否则用 Android 上 FCL 的共享目录。
DEFAULT_SRC = os.environ.get("FCL_MINECRAFT_DIR", "/storage/emulated/0/FCL/.minecraft")

# 默认输出到仓库内（相对仓库根路径推导，不写死本机绝对路径）。
DEFAULT_OUT = REPO_ROOT / "FCL/src/main/assets/easy/preset.zip"

TARGET_VERSION = "fabric-loader-0.20.1-1.21.11"
BASE_VERSION = "1.21.11"

# v1.13：随包 mod 只保留游戏会用到的两种语言。手机端语言是 zh_cn，缺翻译时回退 en_us；
# 其余 20~100 种语言文件在每次资源重载时都会被扫描，却永远不会被选中。
LANG_KEEP = {"en_us.json", "zh_cn.json"}
MINECRAFT_LANG_PARTS = 4  # assets/<namespace>/lang/<file>.json

# 实例目录下永远不带的东西（用户私有 / 临时产物）
INSTANCE_EXCLUDE_DIRS = {
    "saves",                 # 单人存档，是开发者的，不能发给别人
    "logs",                  # 日志
    "crash-reports",
    "xaero",                 # 小地图数据
    "replay_recordings",
    "screenshots",
}
INSTANCE_EXCLUDE_PREFIX = ("XaeroWaypoints_BACKUP",)
INSTANCE_EXCLUDE_FILES = {
    "usercache.json",
    "servers.dat_old",
    "command_history.txt",   # 玩家在游戏里输入过的命令，属于个人数据，不随包分发
    "icon.png",              # 版本图标，各人不同
}

# 实例目录下允许带的子目录（其余顶层目录一律不带）
INSTANCE_INCLUDE_DIRS = {
    "mods",
    "config",
    "shaderpacks",
    "resourcepacks",
    "defaultconfigs",
    ".fabric",               # Fabric 的 remap 缓存，带上能让首次启动少等几分钟
}


def read_preset_version() -> int:
    """从 EasyContract.kt 读取 PRESET_VERSION，避免 manifest 与 App 版本漂移。"""
    contract = (Path(__file__).resolve().parent.parent
                / "FCL/src/main/java/com/tungsten/fcl/easy/EasyContract.kt")
    try:
        m = re.search(r"PRESET_VERSION\s*=\s*(\d+)", contract.read_text(encoding="utf-8"))
        return int(m.group(1)) if m else 0
    except OSError:
        return 0


def human(n: int) -> str:
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024:
            return f"{n:.1f}{unit}"
        n /= 1024
    return f"{n:.1f}TB"


def prepare_mod_jar(src: Path, dst: Path, strip_cloth: bool) -> tuple[int, int]:
    """重打包随包 mod：去掉多余语言文件；若顶层已有 cloth-config，再去掉内嵌旧版。

    返回 (删除的语言文件数, 删除的内嵌 cloth-config jar 数)。只改资源与 fabric.mod.json
    的 jars 声明，不动 class / mixin 配置；Fabric 不校验 mod jar 签名，重打包安全。
    """
    removed_lang = 0
    removed_nested = 0
    with zipfile.ZipFile(src, "r") as zin:
        nested_cloth = set()
        if strip_cloth:
            for name in zin.namelist():
                base = name.rsplit("/", 1)[-1]
                if name.startswith("META-INF/jars/") and base.startswith("cloth-config-") \
                        and base.endswith(".jar"):
                    nested_cloth.add(name)
        with zipfile.ZipFile(dst, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zout:
            for info in zin.infolist():
                name = info.filename
                if name in nested_cloth:
                    removed_nested += 1
                    continue
                parts = name.split("/")
                if (len(parts) == MINECRAFT_LANG_PARTS and parts[0] == "assets"
                        and parts[2] == "lang" and name.endswith(".json")
                        and parts[-1] not in LANG_KEEP):
                    removed_lang += 1
                    continue
                data = zin.read(name)
                if name == "fabric.mod.json" and nested_cloth:
                    try:
                        mod = json.loads(data.decode("utf-8"))
                        jars = mod.get("jars")
                        if isinstance(jars, list):
                            kept = [j for j in jars
                                    if not (isinstance(j, dict) and j.get("file") in nested_cloth)]
                            if kept:
                                mod["jars"] = kept
                            else:
                                mod.pop("jars", None)
                            data = json.dumps(mod, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
                    except Exception:
                        pass
                zout.writestr(info, data)
    return removed_lang, removed_nested


class Collector:
    def __init__(self, src: Path, with_fabric_cache: bool):
        self.src = src
        self.with_fabric_cache = with_fabric_cache
        self.entries: list[tuple[Path, str]] = []   # (磁盘路径, zip 内路径)
        self.skipped: list[str] = []

    def excluded(self, disk: Path, arc: str) -> bool:
        # Veinminer 的客户端附庸只认键盘热键，无键盘时会让连锁挖矿整体失效；
        # 它的更新暂存目录会被模组自动回填同类 jar，两者都不进预置包。
        if disk.name.startswith("veinminer-client-"):
            self.skipped.append(f"排除 Veinminer 客户端附庸: {arc}")
            return True
        # Controlify 只服务手柄；手机无手柄时每次启动都报 HID/libudev 错误，
        # 且唯一被 Zoomify 依赖的 YACL 已作为独立 mod 随包提供。
        if disk.name.startswith("controlify-"):
            self.skipped.append(f"排除 Controlify: {arc}")
            return True
        if "/config/Veinminer/update/" in f"/{arc}":
            self.skipped.append(f"排除 Veinminer 更新暂存: {arc}")
            return True
        return False

    def add(self, disk: Path, arc: str) -> None:
        if disk.is_file():
            if not self.excluded(disk, arc):
                self.entries.append((disk, arc))
        elif disk.is_dir():
            for root, dirs, files in os.walk(disk):
                dirs.sort()
                for f in sorted(files):
                    p = Path(root) / f
                    rel = p.relative_to(disk)
                    arc_path = f"{arc}/{rel.as_posix()}"
                    if not self.excluded(p, arc_path):
                        self.entries.append((p, arc_path))

    def collect(self) -> None:
        s = self.src

        # 1) libraries —— 原版与 Fabric 的全部依赖库，缺一个就起不来
        self.add(s / "libraries", "libraries")

        # 2) 原版实例：只要 json 和 client jar
        vanilla = s / "versions" / BASE_VERSION
        for name in (f"{BASE_VERSION}.json", f"{BASE_VERSION}.jar"):
            if (vanilla / name).is_file():
                self.add(vanilla / name, f"versions/{BASE_VERSION}/{name}")
            else:
                self.skipped.append(f"缺失原版文件: {name}")

        # 3) Fabric 实例：按白名单挑
        inst = s / "versions" / TARGET_VERSION
        if not inst.is_dir():
            raise SystemExit(f"找不到实例目录: {inst}")

        for root, dirs, files in os.walk(inst):
            rel_root = Path(root).relative_to(inst)
            depth = len(rel_root.parts)

            if depth == 0:
                # 实例根：只带顶层文件 + 白名单子目录
                dirs[:] = [d for d in dirs if d in INSTANCE_INCLUDE_DIRS and
                           (d != ".fabric" or self.with_fabric_cache)]
                for f in files:
                    if f in INSTANCE_EXCLUDE_FILES:
                        continue
                    if f.startswith(INSTANCE_EXCLUDE_PREFIX):
                        continue
                    self.add(Path(root) / f, f"versions/{TARGET_VERSION}/{f}")
            else:
                # 子目录内部：正常递归。config/ 下全部保留（含 config/xaero 小地图配置；
                # 顶层的 xaero/ 是航点与地图数据，本来就不在白名单里，不会被打包）；
                # 其余白名单目录仍排掉私有目录名。
                if rel_root.parts and rel_root.parts[0] != "config":
                    dirs[:] = [d for d in dirs if d not in INSTANCE_EXCLUDE_DIRS]
                for f in files:
                    if f in INSTANCE_EXCLUDE_FILES:
                        continue
                    if f.startswith(INSTANCE_EXCLUDE_PREFIX):
                        continue
                    p = Path(root) / f
                    self.add(p, f"versions/{TARGET_VERSION}/"
                                f"{(rel_root / f).as_posix()}")

        # 4) 启动器侧最小配置文件
        lp = s / "launcher_profiles.json"
        if lp.is_file():
            self.add(lp, "launcher_profiles.json")
        nm = s / ".nomedia"
        if nm.is_file():
            self.add(nm, ".nomedia")

        # 去重（walk 可能重复加入）
        seen = set()
        uniq = []
        for disk, arc in self.entries:
            if arc in seen:
                continue
            seen.add(arc)
            uniq.append((disk, arc))
        self.entries = uniq


def main() -> int:
    ap = argparse.ArgumentParser(
        description="生成 FCL-Easy 预置包（含第三方内容，只在本机生成，不要提交到公开仓库）。"
    )
    ap.add_argument("--src", default=DEFAULT_SRC,
                    help="游戏目录（默认取环境变量 FCL_MINECRAFT_DIR，否则为 Android 上 FCL 的共享目录）")
    ap.add_argument("--out", default=str(DEFAULT_OUT),
                    help="输出 zip（默认 FCL/src/main/assets/easy/preset.zip）")
    ap.add_argument("--no-fabric-cache", action="store_true",
                    help="不带 .fabric remap 缓存（包小 50MB，但朋友首次启动要多等几分钟）")
    args = ap.parse_args()

    src = Path(args.src)
    out = Path(args.out)
    if not src.is_dir():
        print(f"[x] 游戏目录不存在: {src}", file=sys.stderr)
        return 1

    t0 = time.time()
    col = Collector(src, with_fabric_cache=not args.no_fabric_cache)
    col.collect()

    if not col.entries:
        print("[x] 没有收集到任何文件", file=sys.stderr)
        return 1

    out.parent.mkdir(parents=True, exist_ok=True)
    if out.exists():
        out.unlink()

    total_raw = 0
    written = 0
    lang_stripped = 0
    lang_jars = 0
    nested_stripped = 0
    nested_jars = 0
    source_sizes = {}
    mod_prefix = f"versions/{TARGET_VERSION}/mods/"
    # 顶层是否已有 cloth-config：有才剥离其它 mod 内嵌的旧版，避免误删唯一副本。
    has_top_cloth = any(
        arc.startswith(mod_prefix) and arc.endswith(".jar")
        and arc.rsplit("/", 1)[-1].startswith("cloth-config-")
        for _, arc in col.entries
    )
    with tempfile.TemporaryDirectory(prefix="fcl-preset-") as tmpdir, \
            zipfile.ZipFile(out, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=1) as z:
        for disk, arc in col.entries:
            try:
                src = disk
                # v1.13：mods 里的 jar 先剥掉多余语言文件/内嵌重复库再打进预置包。
                if arc.startswith(mod_prefix) and arc.endswith(".jar"):
                    stripped = Path(tmpdir) / (arc.rsplit("/", 1)[-1] + ".stripped")
                    removed_lang, removed_nested = prepare_mod_jar(disk, stripped, has_top_cloth)
                    if removed_lang > 0 or removed_nested > 0:
                        src = stripped
                        # 记录改造前的大小：App 升级时只在本地 jar 仍是这个旧版本
                        # （或明显截断）时才替换，避免覆盖用户自己更新过的同名 mod。
                        source_sizes[arc] = disk.stat().st_size
                        lang_stripped += removed_lang
                        if removed_lang > 0:
                            lang_jars += 1
                        nested_stripped += removed_nested
                        if removed_nested > 0:
                            nested_jars += 1
                z.write(src, arc)
                total_raw += src.stat().st_size
                written += 1
            except OSError as e:
                print(f"[!] 跳过 {arc}: {e}")

    size = out.stat().st_size
    manifest = {
        "presetVersion": read_preset_version(),
        "targetVersion": TARGET_VERSION,
        "baseVersion": BASE_VERSION,
        "builtAt": int(time.time()),
        "files": written,
        "rawBytes": total_raw,
        "zipBytes": size,
        "withFabricCache": not args.no_fabric_cache,
        "strippedLangFiles": lang_stripped,
        "strippedLangJars": lang_jars,
        "strippedNestedJars": nested_stripped,
        "sourceSizes": source_sizes,
        "excluded": sorted(INSTANCE_EXCLUDE_DIRS | set(INSTANCE_EXCLUDE_FILES)),
    }
    manifest_path = out.parent / "preset-manifest.json"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2),
                             encoding="utf-8")

    print(f"[ok] {written} 个文件 -> {out}")
    print(f"     原始 {human(total_raw)} / 压缩后 {human(size)} "
          f"({size / total_raw * 100:.1f}%)")
    print(f"     耗时 {time.time() - t0:.1f}s")
    if lang_jars:
        print(f"     语言精简: {lang_jars} 个 mod，删除 {lang_stripped} 个非 en_us/zh_cn 语言文件")
    if nested_jars:
        print(f"     依赖去重: {nested_jars} 个 mod 的内嵌旧版 cloth-config 已移除（{nested_stripped} 个 jar）")
    print("[!] 预置包含 Minecraft 原版文件与第三方 mod / 资源包 / 光影，"
          "只用于本机生成和分发，切勿提交到公开源码仓库。")
    if col.skipped:
        for s in col.skipped:
            print(f"     [!] {s}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
