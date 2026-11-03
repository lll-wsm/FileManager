# Android TV 文件管理器 UI 与交互优化实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 优化 Android TV 文件管理器的 UI 视觉、遥控器焦点微动效，紧凑化顶栏并新增详细列表（List View）与网格视图自由切换，同时严格保持 60fps 满帧性能。

**Architecture:** 保持纯原生 View + RecyclerView 架构。利用 `ViewPropertyAnimator` 硬件加速在卡片获焦时实现 1.06x 平滑缩放；重构 `view_browser.xml` 顶栏为紧凑胶囊双行布局；在 `FileAdapter` 中增加网格与详细列表双 ViewType 支持；在 `BrowserController` 增加视图模式切换与偏好持久化。

**Tech Stack:** Kotlin, Android Native Views, RecyclerView, AndroidX, Gradle.

**Spec:** `docs/superpowers/specs/2026-11-03-ui-optimization-design.md`

## Global Constraints

- compileSdk 34, minSdk 26
- 零第三方 UI 动画重度依赖，不引入 Compose，保持原生 View 极低负载渲染路径
- 遥控器 D-Pad 交互逻辑完整，不得在任何状态下丢焦点
- 所有已有的单元测试必须全部保持 PASS，不得回归

---

### Task 1: 数据模型扩展 `lastModified`

**Files:**
- Modify: `app/src/main/java/com/local/filemanager/fs/FsEntry.kt`
- Modify: `app/src/main/java/com/local/filemanager/fs/LocalFsProvider.kt`
- Modify: `app/src/main/java/com/local/filemanager/ui/FileAdapter.kt`
- Modify: `app/src/test/java/com/local/filemanager/fs/LocalFsProviderTest.kt`

**Interfaces:**
- Consumes: `File.lastModified()`
- Produces: `FsEntry.lastModified: Long`, `FileItem.lastModified: Long`

- [ ] **Step 1: 在 `LocalFsProviderTest.kt` 编写针对 `lastModified` 的测试**
- [ ] **Step 2: 运行测试确认编译/逻辑失败** (`./gradlew testDebugUnitTest`)
- [ ] **Step 3: 修改 `FsEntry.kt` 和 `LocalFsProvider.kt`，在读取条目时记录 `lastModified = file.lastModified()`**
- [ ] **Step 4: 修改 `FileAdapter.kt` 中的 `FileItem` 数据类，增加 `val lastModified: Long = 0L`**
- [ ] **Step 5: 运行测试验证通过** (`./gradlew testDebugUnitTest`)
- [ ] **Step 6: 提交代码** (`git commit -m "feat(fs): add lastModified timestamp to FsEntry and FileItem"`)

---

### Task 2: 资源与样式升级 (颜色、字符串与背景 Drawable)

**Files:**
- Modify: `app/src/main/res/values/colors.xml`
- Modify: `app/src/main/res/values/strings.xml`
- Modify: `app/src/main/res/drawable/bg_tile.xml`
- Create: `app/src/main/res/drawable/bg_tile_list.xml`
- Modify: `app/src/main/res/values/styles.xml`

**Interfaces:**
- Produces:
  - Colors: `tile_stroke_idle`, `tile_focus_glow`
  - Strings: `view_mode_grid`, `view_mode_list`
  - Drawables: `@drawable/bg_tile_list`

- [ ] **Step 1: 在 `colors.xml` 中增加/调优卡片闲置半透明边框与焦点光晕颜色**
- [ ] **Step 2: 在 `strings.xml` 中增加「网格视图」与「列表视图」的文案**
- [ ] **Step 3: 在 `bg_tile.xml` 中为闲置状态添加半透明边框，强化获焦时的深蓝渐变与描边**
- [ ] **Step 4: 创建 `bg_tile_list.xml`，为详细列表模式的单行项提供获焦与选中背景状态选择器**
- [ ] **Step 5: 验证编译** (`./gradlew assembleDebug`)
- [ ] **Step 6: 提交代码** (`git commit -m "style: update theme colors, drawables, and strings for TV UI"`)

---

### Task 3: 布局重构 (紧凑顶栏 + 详细列表项 + 网格卡片优化)

**Files:**
- Modify: `app/src/main/res/layout/view_browser.xml`
- Modify: `app/src/main/res/layout/item_file.xml`
- Create: `app/src/main/res/layout/item_file_list.xml`

**Interfaces:**
- Produces:
  - `item_file_list.xml`: 包含 `id/icon`, `id/name`, `id/date`, `id/size`, `id/check`
  - `view_browser.xml`: 瘦身后的双行紧凑布局（标题与操作水平分布，存储标签与路径紧凑排列）

- [ ] **Step 1: 创建 `item_file_list.xml`，用于列表视图（左图标 28dp + 中长文件名 + 右侧修改日期与大小）**
- [ ] **Step 2: 优化 `item_file.xml`，调整内边距与排版，提升大屏清晰度**
- [ ] **Step 3: 重构 `view_browser.xml` 顶栏，压缩垂直高度至约 85dp，增大 RecyclerView 可视区**
- [ ] **Step 4: 编译检查 XML 正确性** (`./gradlew assembleDebug`)
- [ ] **Step 5: 提交代码** (`git commit -m "layout: compact topbar layout and add item_file_list"`)

---

### Task 4: `FileAdapter.kt` 支持双 ViewType 与 1.06x 焦点微缩放

**Files:**
- Modify: `app/src/main/java/com/local/filemanager/ui/FileAdapter.kt`

**Interfaces:**
- Consumes: `FileItem`, `item_file.xml`, `item_file_list.xml`
- Produces:
  - `FileAdapter.viewMode: ViewMode`
  - 硬件加速 `ViewPropertyAnimator` 缩放实现
  - `onViewRecycled` 重置缩放状态

- [ ] **Step 1: 定义 `enum class ViewMode { GRID, LIST }`，在 `FileAdapter` 中增加 `var viewMode: ViewMode` 支持**
- [ ] **Step 2: 实现 `getItemViewType(position)` 根据 `viewMode` 返回 `VIEW_TYPE_GRID` 或 `VIEW_TYPE_LIST`**
- [ ] **Step 3: 在 `onCreateViewHolder` 中根据类型分别 inflate `item_file.xml` 与 `item_file_list.xml`**
- [ ] **Step 4: 在 ViewHolder 的 `bind` 中挂载 `OnFocusChangeListener`，实现 1.06x 硬件加速呼吸缩放与 Z 轴抬升**
- [ ] **Step 5: 在 `onViewRecycled` 中重置 `itemView.scaleX = 1f; itemView.scaleY = 1f; itemView.translationZ = 0f`**
- [ ] **Step 6: 验证编译与单测** (`./gradlew testDebugUnitTest`)
- [ ] **Step 7: 提交代码** (`git commit -m "feat(ui): support grid/list view types and 1.06x focus scale in FileAdapter"`)

---

### Task 5: `BrowserController.kt` 接入视图模式切换与偏好持久化

**Files:**
- Modify: `app/src/main/java/com/local/filemanager/ui/BrowserController.kt`

**Interfaces:**
- Consumes: `FileAdapter.viewMode`, `KEY_VIEW_MODE`
- Produces: 动态在 `GridLayoutManager` 与 `LinearLayoutManager` 间平滑切换

- [ ] **Step 1: 在 `BrowserController` 中增加 `viewMode` 状态与 SharedPreferences 持久化读取**
- [ ] **Step 2: 修改 `showViewOptions()` 弹窗，加入「视图模式：网格 / 详细列表」切换选项**
- [ ] **Step 3: 实现 `applyLayoutManager()` 方法，根据 `viewMode` 切换 `GridLayoutManager(spanCount)` 或 `LinearLayoutManager`**
- [ ] **Step 4: 在 `buildItems` 中传递文件的修改时间 `lastModified`**
- [ ] **Step 5: 验证遥控器焦点寻路与刷新逻辑无丢焦**
- [ ] **Step 6: 提交代码** (`git commit -m "feat(ui): integrate view mode toggle and layout persistence in BrowserController"`)

---

### Task 6: 全面构建验证与效果测试

**Files:**
- Test all: `./gradlew testDebugUnitTest`
- Build all: `./gradlew assembleDebug`

- [ ] **Step 1: 执行全量单元测试确认 100% 通过**
- [ ] **Step 2: 执行全量编译打包生成 APK**
- [ ] **Step 3: 检查 APK 输出产物有效性与大小**
- [ ] **Step 4: 提交最终完成状态**
