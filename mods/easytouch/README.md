# EasyTouch（FCL-Easy 自研触屏模组）

客户端 Fabric 模组，只依赖 Fabric Loader 与 Minecraft 1.21.11，不需要 Fabric API。
**不依赖键盘**（Shift/Ctrl/Alt 一律不用）：只接管鼠标左键（物理鼠标与触屏模拟出的左键走同一条路径）。

## 功能（v1.2.0）

### 1. 长按结果槽渐加速合成（替代 v1.8 的「合成按钮 + 点箭头」）

- 在**任何有合成结果槽的界面**都能用：背包 2×2、工作台、切石机、以及输出槽底层为
  `CraftingResultInventory` / `CraftingResultSlot` 的模组合成站。
  熔炉/高炉/烟熏炉/铁砧等输出槽不会被接管。
- 操作：鼠标光标为空时，**左键按在结果物品上**。
  - 按住不足 300ms 松开＝普通点击，拿一次产物（补发一次 `PICKUP`）。
  - 按住 ≥300ms：开始连续合成（对结果槽发 `QUICK_MOVE`）；间隔从 400ms 起，
    在按住的前 2 秒内线性降到 100ms，之后保持 100ms（`SpeedCurve`）。
  - 松开、换界面、关界面 → 立即停止。结果槽暂时为空（服务器同步瞬态/背包满）时先等 1 秒再复位，
    避免网络稍慢就把整次长按提前结束；光标非空时同样最多保留 1 秒。
  - 按下期间原版点击/松开事件都被取消，不会多拿一次、也不会把产物拿在光标上。
- 不检查也不依赖任何键盘修饰键。物理鼠标左键可直接按住；触屏需要 FCL 的 Mouse Mode 为默认的
  **CLICK**（按下即发 left down、抬起发 up），或在 SLIDE 模式下按住屏幕上的 **×** 键（它绑定左键）。
  SLIDE 模式的手指长按不会产生按住事件（FCL 行为，非本模组能感知）。

### 2. 「整理」按钮（40×16 GUI 像素）

- 所有带玩家主背包槽（index 9..35）的 `HandledScreen` 都会显示（背包、工作台、切石机、熔炉、箱子……）；
  创造模式背包没有主背包槽，自动不显示；窄屏且配方书整屏接管时也不显示（避免隐形按钮）。
- 位置：优先 GUI 正下方 `y + backgroundHeight + 6`；放不下改 GUI 正上方；再放不下放进 GUI 顶部栏右侧
  `y + 1`；最后夹到屏幕可见范围内。矩形逻辑与点击命中共用一份几何。
- 点击效果（**先合并未满堆叠，再排序**；两个区域分别处理，重复点击结果稳定/幂等）：
  - 所有界面都整理**玩家主背包**（槽位 index 9..35，不含快捷栏/装备/副手）。
  - **只有真实存储容器界面**（箱子/木桶 `GenericContainerScreen`、潜影盒 `ShulkerBoxScreen`、
    发射器/投掷器 `Generic3x3ContainerScreen`、漏斗 `HopperScreen`）才额外整理容器槽位；
    熔炉、切石机、工作台、铁砧等只整理玩家主背包，绝不碰输入/输出槽。
  - 合并：同一区域内，**物品与组件都相同**（1.21.11 Yarn
    `ItemStack.areItemsAndComponentsEqual`，附魔/药水/潜影盒内容等组件都参与比较）且未满的
    堆叠合并成满堆叠；不同组件的同种物品绝不合并。每次合并只用原版左键 `PICKUP`：
    拿起来源整组 → 点目标堆 → 光标仍有剩余就点回来源槽。光标在开始前已确认为空，
    每一步后都检查光标为空，不拆分堆叠、不丢物品、不复制物品。
  - 排序：按物品注册 ID 稳定排序，只移动整组；同物品同组件的堆叠不互换（否则会被原版点击合并），
    同物品不同组件可以交换但不会合并。
  - 全部移动都用原版槽位点击完成，单机/多人可用；不依赖键盘。
- 光标上有物品时不整理，保留提示「先把鼠标上的物品放下，再点整理」。

## 关键实现（1.21.11 Yarn）

- `HandledScreenMixin`
  - `@Inject` 到 `HandledScreen.renderMain(DrawContext,int,int,float)` 的 TAIL 绘制按钮。
    1.21.11 的 `InventoryScreen → RecipeBookScreen.render` 直接调用 `HandledScreen.renderMain`
    （不是 `super.render`），所以注入 `render` 会漏掉背包/工作台；注入 `renderMain` 覆盖全部界面。
  - `@Shadow private getSlotAt(double,double)`（HandledScreen 自身的 private 方法）并通过
    `EasyScreenAccess` 暴露给 `MouseMixin`。
  - 实现 `EasyScreenAccess`（`getSlotAt`、`hasSortButton`、`isOverSortButton`），矩形计算集中在 mixin 内。
- `MouseMixin`
  - `@Inject` 到 `Mouse.onMouseButton(long, MouseInput, int)` 的 HEAD（可取消）。
    action 1=按下、0=松开；`MouseInput.button()` 0=左键；窗口句柄不匹配/有 Overlay 时不处理。
  - 坐标用 `client.mouse.getScaledX(getWindow()) / getScaledY(...)` 取 GUI 坐标。
    **注意：1.21.11 的 `Mouse.getX()/getY()` 是窗口像素坐标（未缩放），不是 GUI 坐标**；
    原版 `onMouseButton` 内部也是用 getScaledX/getScaledY 构造 `Click`。
  - 按下：先命中整理按钮 → `SortHelper.sort` 并取消事件；否则命中结果槽且光标为空 → 交给
    `CraftTask.beginPress` 并取消原版点击。松开：若属于被接管的按下 → 取消原版松开。
- `RecipeBookScreenMixin`
  - 只读 `@Shadow` `narrow` 与 `recipeBook`，暴露「窄屏且配方书打开」状态。
    该状态下原版不调用 `renderMain`，由配方书整屏接管，此时隐藏整理按钮并让结果槽 `getSlotAt`
    返回 null（原版 `isPointWithinBounds` 已经返回 false），不会出现看不见却能点的区域。
- `CraftTask`：长按状态机；`MinecraftClient.tick` TAIL（`MinecraftClientMixin`）驱动 tick。
  每次点击前都检查结果槽非空、光标为空；UI 被关掉/换屏时 tick 里复位。
  新增 `CraftTask.cancel()`：点「整理」前、以及仍处于长按状态却又收到一次新的左键按下时先复位，
  避免松开事件丢失后旧状态继续在 tick 里触发合成点击（`MouseMixin`）。
- `SortHelper`：
  - 先 `mergeRegion` 再 `sortRegion`；玩家主背包与容器是两份独立的槽位列表，各自合并、各自排序，
    区域之间不搬运物品。
  - 合并：每轮在区域内找一对「同物品同组件、都未满」的堆叠（位置 i 为目标、j>i 为来源），
    依次 `PICKUP` 来源槽、目标槽；若光标仍有剩余（目标装不下）再 `PICKUP` 来源槽把余量放回。
    每成功一次「未满堆叠」数量至少减一，最多 n-1 次；随后校验目标/来源数量之和与点击前一致、
    目标仍是原物品+组件、光标为空，任何异常立即停止本区域合并并跳过排序（宁可少整理，不冒险）。
    组件比较统一走 private `isSameStack` → `ItemStack.areItemsAndComponentsEqual`
    （用 mapped 1.21.11+build.6 jar 的 `javap` 实测确认：`areItemsAndComponentsEqual(ItemStack, ItemStack)`、
    `getMaxCount()`、`Slot.getMaxItemCount(ItemStack)` 均存在；没有 `isSameItemSameComponents` 实例方法）。
  - 排序：读快照 → 按注册 ID 稳定排序 → 选择排序式交换；同物品同组件不互换（避免合并），
    同物品不同组件允许交换。
  - 所有确定只点击 `SlotActionType.PICKUP`（鼠标左键、button=0），不读取任何键盘状态。
- `TouchUi` / `HandledScreenMixin`：「整理」按钮的 `Text` 提为 `TouchUi.SORT_LABEL` 静态常量，绘制时复用，
  去掉每帧 `Text.literal` 的临时分配（不往 Mixin 目标类里加静态字段）；按钮几何/可见性逻辑不变。
- `SpeedCurve`：纯函数速度曲线，`intervalMs(0)=400`、`intervalMs(1000)=250`、
  `intervalMs(2000)=100`、之后 250ms 以上保持 100。

## 构建（2026-12 实测）

需要：

- JDK 21（实测 `openjdk 21.0.13`）
- Gradle 9.8.x（v1.2.0 实测 **9.8.1**，v1.1.0 实测 9.8.2；Gradle 8.14.4 带不动 Loom 1.14+）
- Loom **1.14.10**
- Yarn mappings `1.21.11+build.6`
- Minecraft `1.21.11`、Fabric Loader `0.20.1`

在仓库根目录执行：

```bash
export JAVA_HOME=/path/to/jdk-21
export PATH="$JAVA_HOME/bin:$PATH"
cd mods/easytouch
gradle --no-daemon build --offline   # 依赖已有缓存时可加 --offline
# 产物：build/libs/easytouch-1.2.0.jar
```

注意：Loom 1.19.7 要求 JDK 25，Loom 1.20.2 要求 Gradle 9.9；Gradle 8.14.4 带不动 Loom 1.14+。
1.21.11 的输入事件已改成 `Click` 记录：`HandledScreen.mouseClicked(Click, boolean)`；
`Mouse.getX()/getY()` 是窗口像素坐标，GUI 坐标要 `getScaledX/getScaledY`。

## 已知限制 / 真机验证点

- 服务端按 `onClickSlot` 的 revision 机制不会丢弃 100ms 连点（实测字节码：仍执行并 updateToClient）。
  高延迟多人服务器里结果槽可能短暂为空；现在有 1 秒宽限，网络抖动不会立刻打断，但连续 1 秒都没有
  可合成结果仍会停止，需要真机确认常见网络下能连续合成到材料用完。
- 长按中若松开事件丢失（例如触摸/窗口焦点异常），会在结果槽连续 1 秒不可合成或换界面时自动停止；
  停止前可能多合成几次。FCL 侧已同步加固 `TouchPad`（跨模式补发左键 up、capture 长按回调加模式检查），
  减少触屏按住时切界面造成卡键的概率。
- 创造模式背包不显示整理按钮（没有主背包槽）；展示框/自定义模组界面若没有标准结果槽不会触发长按合成。
- 窄屏（GUI 宽度 < 379）且配方书打开时，原版用配方书整屏接管库存界面，此时整理按钮与结果槽都隐藏，
  需先关闭配方书（原版行为）。
- 按钮的「顶部栏右侧」是兜底位置；在极小高度下可能压到标题右侧的界面内容，需要真机确认极端分辨率。
- v1.2.0 的合并逻辑尚未真机点击验证（按任务要求只做编译与逻辑/模拟验证）。需要真机确认：
  箱子/潜影盒/发射器/漏斗中合并+排序后光标为空、物品总数不变；附魔书/药水/带内容潜影盒等
  不同组件同种物品不被合并；多人服务器有延迟时连续点击仍能正确合并（若某一步数量与客户端预期
  不一致，本模组会立即停止该区域合并并跳过排序，不会继续点击）。
- 合并与排序只在各自区域内进行：容器里的物品不会与玩家主背包合并，快捷栏/装备/副手/功能槽仍不整理。
- 按钮不区分「只排序」与「合并+排序」，单次点击总是先合并再排序（幂等，第二次点击不会再改变结果）。
