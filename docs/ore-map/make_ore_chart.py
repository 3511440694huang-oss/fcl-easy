#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成《我的世界 1.21.11 挖矿层数速查表》PNG。需要 PIL 与 Noto Sans CJK SC 字体。"""
from PIL import Image, ImageDraw, ImageFont
from pathlib import Path

S = 2
W, H = 1080, 1920
BG = (31, 31, 31)
CARD = (40, 40, 42)
ACCENT = (168, 199, 250)
TEXT = (227, 227, 227)
MUTED = (154, 160, 166)
GRID = (60, 64, 67)
FREG = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
FBOLD = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"


def F(size, bold=False):
    return ImageFont.truetype(FBOLD if bold else FREG, int(size * S), index=2)


f_tag = F(22, True)
f_title = F(58, True)
f_sub = F(24)
f_cardh = F(30, True)
f_legend = F(21)
f_axis = F(21)
f_ore = F(27, True)
f_best = F(22, True)
f_rowb = F(27, True)
f_row = F(27)
f_note = F(23)
f_foot = F(20)

img = Image.new("RGB", (W * S, H * S), BG)
d = ImageDraw.Draw(img)


def sc(*vals):
    return [int(v * S) for v in vals]


def card(x, y, w, h, r=28, fill=CARD):
    d.rounded_rectangle(sc(x, y, x + w, y + h), radius=r * S, fill=fill)


def text(x, y, s, font, fill, anchor="la"):
    d.text((x * S, y * S), s, font=font, fill=fill, anchor=anchor)


def dot(cx, cy, r, fill, outline=None, width=0):
    d.ellipse(sc(cx - r, cy - r, cx + r, cy + r), fill=fill, outline=outline, width=int(width * S))


# ---------- 顶部 ----------
text(48, 34, "MINECRAFT · JAVA 1.21.11", f_tag, ACCENT)
text(48, 68, "我的世界 挖矿层数速查表", f_title, TEXT)
text(48, 150, "Y = F3 / 小地图里中间那个数 · 海平面约 63 · 世界高度 -64 ~ 320", f_sub, MUTED)

# ---------- 图表卡 ----------
C1_Y = 204
card(32, C1_Y, 1016, 1000)
text(64, C1_Y + 24, "各矿石生成高度（Y）", f_cardh, TEXT)
text(1024, C1_Y + 30, "色条 = 生成范围　白点 = 最集中", f_legend, MUTED, anchor="ra")

PLOT_X0, PLOT_X1 = 176, 1012
PLOT_Y0, PLOT_Y1 = C1_Y + 108, C1_Y + 108 + 786   # 320 -> -64


def yy(v):
    return PLOT_Y0 + (320.0 - v) / 384.0 * (PLOT_Y1 - PLOT_Y0)


for tick in (320, 256, 192, 128, 64, 0, -64):
    y = yy(tick)
    d.line(sc(PLOT_X0 - 8, y, PLOT_X1, y), fill=GRID, width=int(1.2 * S))
    text(154, y, str(tick), f_axis, MUTED, anchor="rm")

ores = [
    ("煤", 0, 320, [96], (160, 166, 173)),
    ("铜", -16, 112, [48], (217, 139, 95)),
    ("铁", -64, 320, [16, 232], (214, 217, 222)),
    ("金", -64, 32, [-16], (244, 197, 66)),
    ("青金石", -64, 64, [0], (76, 125, 240)),
    ("红石", -64, 16, [-59], (229, 72, 77)),
    ("钻石", -64, 16, [-59], (87, 217, 232)),
    ("绿宝石", -16, 320, [232], (52, 211, 153)),
]

n = len(ores)
col_w = (PLOT_X1 - PLOT_X0) / n
bar_w = 44
for i, (name, lo, hi, bests, color) in enumerate(ores):
    cx = PLOT_X0 + col_w * (i + 0.5)
    top = yy(hi)
    bot = yy(lo)
    d.rounded_rectangle(sc(cx - bar_w / 2, top, cx + bar_w / 2, bot), radius=13 * S, fill=color)
    for b in bests:
        y = yy(b)
        d.line(sc(cx - bar_w / 2 - 9, y, cx + bar_w / 2 + 9, y), fill=(20, 20, 20), width=int(7 * S))
        d.line(sc(cx - bar_w / 2 - 9, y, cx + bar_w / 2 + 9, y), fill=(255, 255, 255), width=int(3.2 * S))
        dot(cx, y, 6.5, (255, 255, 255), outline=(20, 20, 20), width=2.2)
    text(cx, PLOT_Y1 + 16, name, f_ore, TEXT, anchor="ma")
    text(cx, PLOT_Y1 + 54, " / ".join(str(b) for b in bests), f_best, ACCENT, anchor="ma")

# ---------- 懒人总结 ----------
C2_Y = C1_Y + 1000 + 22
card(32, C2_Y, 1016, 300)
text(64, C2_Y + 24, "懒人总结", f_cardh, ACCENT)

rows = [
    ((87, 217, 232), [("钻石 / 红石", "b", TEXT), ("　Y=-59", "b", ACCENT), ("（怕岩浆就 -54）", "r", MUTED)]),
    ((214, 217, 222), [("铁", "b", TEXT), ("　Y=16", "b", ACCENT), ("；高山 232 也很多", "r", MUTED)]),
    ((244, 197, 66), [("煤 / 铜 / 金 / 青金石", "b", TEXT), ("　96 / 48 / -16 / 0", "b", ACCENT), ("（按顺序）", "r", MUTED)]),
    ((52, 211, 153), [("绿宝石", "b", TEXT), ("　去高山，", "r", MUTED), ("232", "b", ACCENT), (" 附近最多", "r", MUTED)]),
]
for idx, (bullet, segs) in enumerate(rows):
    y = C2_Y + 76 + idx * 50
    dot(76, y + 16, 6, bullet)
    x = 96
    for s, kind, color in segs:
        font = f_rowb if kind == "b" else f_row
        text(x, y, s, font, color)
        x += d.textlength(s, font=font) / S

# ---------- 备注 ----------
C3_Y = C2_Y + 300 + 22
card(32, C3_Y, 1016, 252)
notes = [
    "• Y=0 以下矿石变为深板岩矿石，掉落不变，只是挖得慢一点。",
    "• 红石、钻石、金、绿宝石需要铁镐及以上；先挖铁（Y=16）做铁镐。",
    "• 下界：远古残骸 8~24 层最多（范围到 119），挖 15 左右。",
    "• 下界石英 / 下界金矿：10~117 层都有。",
]
for idx, s in enumerate(notes):
    text(64, C3_Y + 28 + idx * 46, s, f_note, (201, 204, 208))
    if d.textlength(s, font=f_note) / S > 960:
        print("OVERFLOW note", idx, d.textlength(s, font=f_note) / S)

text(W / 2, H - 50, "数据按 Minecraft Java 1.21.11 游戏内生成配置整理 · 2026-12", f_foot, MUTED, anchor="ma")

out = Path(__file__).resolve().parent / "我的世界挖矿层数速查.png"
img.resize((W, H), Image.LANCZOS).save(out, optimize=True)
print("saved", out, W, H)
