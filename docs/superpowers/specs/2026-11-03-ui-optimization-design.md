# Android TV 文件管理器 UI 与交互优化设计方案

- **日期**：2026-11-03
- **分支目标**：升级 Android TV 文件管理器 UI 视觉层次、遥控器手感与多视图支持
- **性能基准约束**：保持 60fps 满帧率（MiTV Amlogic 32 位低功耗芯片），纯原生 View + 硬件加速，杜绝丢帧

---

## 一、背景与设计目标

原有界面具备优秀的原生性能与纯净度，但在大屏 10 英尺客厅交互与现代 TV 审美上有较大提升空间：
1. **焦点缺乏动感**：卡片获焦仅靠静态 2dp 蓝边和底色切换，缺乏现代 TV（如 Apple TV / 极光 TV）的呼吸缩放感与空间层次。
2. **顶栏空间浪费**：标题、长路径、存储切换和操作按钮采用多行垂直堆叠（高度约 160dp），导致主文件网格可视面积受限。
3. **单一网格视图**：仅支持 4/5/6 列网格，面对长文件名（如影视合集、安装包、字幕）排查时信息密度低、扫读困难。
4. **多媒体展示保守**：图片与视频缩略图仅为 56×56dp 小图标，未充分发挥电视大屏的视觉优势。

---

## 二、详细优化方案与技术架构

### 1. 遥控器焦点微动效（TV Focus Polish）
* **硬件加速平滑缩放**：
  * 在 `FileAdapter` 中，为所有卡片与操作项挂载轻量焦点监听：
    ```kotlin
    itemView.setOnFocusChangeListener { v, hasFocus ->
        val scale = if (hasFocus) 1.06f else 1.0f
        val z = if (hasFocus) 8f else 0f
        v.animate()
            .scaleX(scale)
            .scaleY(scale)
            .translationZ(z)
            .setDuration(120)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }
    ```
  * 在 ViewHolder 复用与解绑时重置 `scaleX = 1f`, `scaleY = 1f`, `translationZ = 0f`，防止滚动复用异常。
* **背景与发光边缘**：
  * `bg_tile.xml`：常态下增加浅色微透边框（`#1AFFFFFF`）提高在低对比度电视面板上的可读性；
  * 获焦时采用外发光层次与深蓝渐变色（`#1E3A5F` + `#4C9AFF` 边框）。

### 2. 顶栏瘦身与紧凑胶囊布局
* **合并压缩高度**：
  * 将原有的「标题 + 面包屑文本 + 存储切换 + 操作按钮」整合为**双行紧凑胶囊结构**：
    * 第一行：左侧「可交互面包屑胶囊」（显示当前路径层级），右侧「操作按钮胶囊组」（视图、新建、粘贴、多选）；
    * 第二行：水平平铺的「存储设备标签」（内部存储、U盘等），附带已用/总量简报。
  * 整体顶部高度从 ~160dp 压缩至 ~85dp，为下方 RecyclerView 腾出一整行卡片的显示空间。

### 3. 双视图模式支持（网格 Grid + 详细列表 List）
* **支持模式**：
  * `ViewMode.GRID`（4/5/6 列，默认 5 列网格，沉浸封面）；
  * `ViewMode.LIST`（单列垂直详细列表，适合长文件名排查与大量文件管理）。
* **列表视图项设计 (`item_file_list.xml`)**：
  * 左侧：28×28dp 类型图标或微缩略图；
  * 中间：单行居左长文件名（14sp，自动省略）；
  * 右侧：修改日期（`yyyy-MM-dd HH:mm`）+ 文件大小（右对齐）。
* **切换机制**：
  * 在「视图」选项弹窗中加入「切换为列表视图 / 网格视图」；
  * `BrowserController` 动态切换 RecyclerView 的 `LayoutManager`（`GridLayoutManager` vs `LinearLayoutManager`）；
  * 用户偏好存入 SharedPreferences（`KEY_VIEW_MODE`）。

### 4. 数据模型与信息增强
* **`FsEntry` / `FileItem` 扩展**：
  * 增加 `lastModified: Long` 属性（来自 `File.lastModified()`，由 `LocalFsProvider` 扫描时一次性读取，开销可忽略）；
  * 列表视图中根据 `lastModified` 格式化展示日期；
  * 文件夹卡片在副标题展示文件夹修改日期或状态，不再是单纯留空。

---

## 三、文件变更清单

| 文件路径 | 变更类型 | 说明 |
|---|---|---|
| `docs/superpowers/specs/2026-11-03-ui-optimization-design.md` | 新增 | 设计规范文档 |
| `app/src/main/res/values/colors.xml` | 修改 | 微调对比度、卡片微透描边色、焦点光晕颜色 |
| `app/src/main/res/values/strings.xml` | 修改 | 新增视图切换（网格/列表）文案与格式化字符串 |
| `app/src/main/res/drawable/bg_tile.xml` | 修改 | 增加闲置微边框、强化获焦样式 |
| `app/src/main/res/drawable/bg_tile_list.xml` | 新增 | 列表视图项的专用背景选择器 |
| `app/src/main/res/layout/view_browser.xml` | 修改 | 顶部布局重构紧凑化，减少空白占用 |
| `app/src/main/res/layout/item_file.xml` | 修改 | 网格卡片视觉优化、支持大缩略图比例与左对齐排版 |
| `app/src/main/res/layout/item_file_list.xml` | 新增 | 详细列表模式项布局 |
| `app/src/main/java/com/local/filemanager/fs/FsEntry.kt` | 修改 | 添加 `lastModified` 字段 |
| `app/src/main/java/com/local/filemanager/fs/LocalFsProvider.kt` | 修改 | 扫描时提取 `lastModified` |
| `app/src/main/java/com/local/filemanager/ui/FileAdapter.kt` | 修改 | 支持网格/列表双 ViewType，集成焦点 1.06x 硬件加速缩放 |
| `app/src/main/java/com/local/filemanager/ui/BrowserController.kt` | 修改 | 接入列表视图切换、布局管理、保存偏好设置 |
| `app/src/test/java/com/local/filemanager/fs/LocalFsProviderTest.kt` | 修改 | 补充 `lastModified` 测试用例 |

---

## 四、自审与验证策略

1. **测试验证**：
   * 运行 `./gradlew testDebugUnitTest` 验证所有文件系统 Provider 与工具类的逻辑测试无回归；
2. **编译验证**：
   * 运行 `./gradlew assembleDebug` 确保 XML 与 Kotlin 代码编译完全正常；
3. **交互与焦点检查**：
   * 确保 D-pad 遥控器在网格模式、列表模式、顶栏操作按钮与存储标签之间的上下左右寻路顺畅无阻；
   * 确保 ViewHolder 复用时动画状态彻底清理，无残存放大或偏移。
