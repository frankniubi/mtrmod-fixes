# MTR Route Texture Offload — Handoff

_Generated: 2026-07-26_

---

## 你的原始需求（按优先级）

1. **Task #1** ✅ 修复 destination sign 时间文字左右颠倒（sec/秒、min/分鐘、"45 秒"→"秒 54"）
2. **Task #2** 🔴 Destination sign 支持多目的地同时展示 + 可自定义顶部标题「往XXX方向|To XXX」（参考 PIDS"隐藏信息"模式）
3. **Task #3** 🔴 Route sign 支持多月台同时选择（仅 Railway 类别），允许自定义带线路色的「月台」标题
4. **Task #4** 🔴 Railway route sign 文案修正：终点站后有连续站点 → 末尾加「经 Via」；环线 → 不写「返回XX月台」改写「环 Loop」
5. **Task #5** 🟡 渲染性能探索（初始标记非必要，后确认"都修都搞"纳入范围）

---

## 已完成

### Task #1 — 全部完成，73 个测试绿 ✅

**根本原因：**
`DestinationSignAtlasLayout.readableSourceX()` 在服务端 rasterize 时提前翻转了 x 坐标，导致 atlas 里的字形本身就是镜像的；client 端 `drawAtlasQuad` 再次翻转，字形变回正常，但 ETA 数字（纯 UV 贴图，不走 atlas rasterize）只经历了一次翻转，结果显示为镜像。

**修复方式：**
- 删除 `readableSourceX()`，所有坐标保持 design-space
- Mirror 逻辑集中到 `drawAtlasQuad`/`drawDynamicQuad` 里，用
  `left = composition.widthBlocks - (quad.x + quad.width) * scale` 实现
- 同步修改 forge 镜像文件
- 更新三个测试类，重新生成 golden fixtures
- `DESTINATION_SIGN_RENDERER_VERSION` 升至 4

**已修改文件：**

| 文件 | 改动 |
|------|------|
| `fabric/…/route/DestinationSignAtlasLayout.java` | 删除 `readableSourceX()` |
| `fabric/…/route/DestinationSignAtlasRenderer.java` | 移除全部 8 处 `readableSourceX()` 调用 |
| `fabric/…/render/RenderDestinationSign.java` | Mirror 移至 `drawAtlasQuad`/`drawDynamicQuad` |
| `fabric/…/route/RouteAssetProtocol.java` | `DESTINATION_SIGN_RENDERER_VERSION = 4` |
| `fabric/…/test/…/RenderDestinationSignTest.java` | 更新 ETA x 坐标断言 |
| `fabric/…/test/…/DestinationSignAtlasRendererTest.java` | 重命名镜像相关测试方法 |
| `fabric/…/test/…/DestinationSignAtlasLayoutTest.java` | 删除 `staticAtlasColumnsMirrorIntoReadableFaceSourceSpace` |
| `fabric/…/test/resources/…/destination-sign-fixtures.sha256` | 重新生成 goldens |
| `forge/…/` (同名四个文件) | 从 fabric 同步 |

---

## 探索结论（Tasks #2–#5 尚未实现）

所有相关源文件已读完，以下是精确改动清单。

---

### Task #2：多目的地 + 自定义 Header

**当前状态：** 整条链路只支持单目的地。`DestinationSignConfigScreen` 里虽然用
`LongAVLTreeSet selectedDestination`，但 `openDestinationSelector` 回调只取 `firstLong()`，其余全部单值。

#### 需要改动的文件

**`DestinationSignConfig.java`**
- `long destinationStationId` → `Set<Long> destinationStationIds`
- 新增 `String customHeader`（空串 = 自动从目的地名生成）
- NBT key: `destination_station_ids`（`_count` + `_0`/`_1`/…模式）+ `custom_header`
- 保留 `getDestinationStationId()` 返回 first，向后兼容

**`PacketUpdateDestinationSignConfig.java`**
- Wire format 追加：destinations 数量（int）+ 每个 destId（long）+ headerText（writeString）
- `Payload.validateAgainst()` → `DestinationSignAssetSnapshot.create()` 传 Set

**`RouteAssetCanonicalKeyFactory.java`**
- `destinationSign()` 参数 `d`：从 `Long.toString(id)` 改为多个 id 排序后逗号连接（如 `"123,456"`）
- 新增参数 `hdr`（custom header 的 URL 编码；空时省略或空串）
- `DESTINATION_SIGN_PARAMETERS = Set.of("d", "eta", "h", "hdr", "s", "v", "w")`（比现在多 `hdr`）
- `decodeDestinationSign()` 相应解析

**`DestinationSignAssetSnapshot.java`**
- `create()` 接收 `Set<Long> destinationStationIds`
- `destinationStationName` 字段语义变成 header text：
  - customHeader 非空 → 直接用
  - 空 → 从各目的地名拼接「往A/B方向|To A/B」
- `headerCycles` 保持 `Math.max(2, segmentCount(headerText))`，逻辑不变

**`DestinationSignDirectServiceModel.java`**
- `project()` 从单 destId 改为接收 `Set<Long> destinationStationIds`
- 合并所有目的地的可达路线 Option 列表，按 routeOrder 排序
- 去重：同一条路线经过多个选定目的地，只计一次

**`DestinationSignScreenModel.java`**
- `long destinationStationId` → `Set<Long> destinationStationIds`
- `selectDestination(long)` 改为 toggle（add/remove）
- 新增 `String customHeader`
- `toConfig()` 构造新版 Config

**`DestinationSignConfigScreen.java`**
- `openDestinationSelector()` 改为 multi-select（`DashboardListSelectorScreen` 第4参数 `singleSelect=false`）
- 回调改成 `model.selectDestinations(selectedDestination)`（传整个 Set）
- 新增 `TextFieldWidget` 用于 customHeader（留空 = 自动）

**`ConfiguredSignAssetIndex.java` + `DestinationSignConfiguredEntry.java`**
- NBT 里 `destination_id` 改成存多个 ID（`_id_count` + `_id_0..n`）
- `canonicalAssetIdentity()` 含全部 ID 排序后的字符串

**`RouteAssetDependencyCatalog.java`**
- `writeDestinationSignDependencies()` 写入全部 destination IDs + names 进 fingerprint

**`DestinationSignAtlasRenderer.java`** — **无需改**，`drawHeader()` 已直接用 `snapshot.getDestinationStationName()`，只要 Snapshot 把正确 header text 放进那个字段即可。

**收尾：**
- `DESTINATION_SIGN_RENDERER_VERSION` 从 4 升到 5
- 重新生成 golden fixtures：
  ```
  UPDATE_DESTINATION_SIGN_GOLDENS=1 ./gradlew :fabric:test --tests "*DestinationSignAtlasRenderer*"
  ```
- Forge 同步：`DestinationSignConfig`, `PacketUpdateDestinationSignConfig`, `RouteAssetCanonicalKeyFactory`, `DestinationSignAssetSnapshot`, `DestinationSignConfiguredEntry`, `RouteAssetDependencyCatalog`, `RouteAssetProtocol`

---

### Task #3：Route Sign 多月台 + 自定义 Header

**当前状态：** `RouteSignConfigScreen` 里 `selectedPlatformIds` 是 `LongAVLTreeSet`，但 `onClose2()` 只取 `firstLong()` 送 `PacketUpdateRouteSignConfig`；`BlockEntityBase` 只存单个 `platformId`。

#### 需要改动的文件

**`BlockRouteSignBase.BlockEntityBase`**
- 新增 `Set<Long> platformIds`（保留 `long platformId` 作主 ID 向后兼容）
- 新增 `String customPlatformHeader`
- NBT key: `platform_ids_count` + `platform_id_0..n` + `custom_platform_header`
- `setData()` 扩展签名

**`PacketUpdateRouteSignConfig.java`**
- Wire 追加：platformIds 数量 + 各 ID + headerText

**`RouteSignConfigScreen.java`**
- `onClose2()` 不再取 `firstLong()`，改传整个 Set
- 新增文本输入框用于 customPlatformHeader
- 多月台限制：`styleMode == RouteSignStyleMode.RAILWAY` 时才允许多选，非 RAILWAY 自动回退单选

**`ConfiguredSignAssetIndex.java`**
- Route sign entry 原来只存 `primaryId`（单 platformId）→ 改存多个 ID
- `canonicalAssetIdentity()` 含全部 ID 排序后字符串，防止 A+B / B+A 生成两份资产

**`RouteAssetDependencyCatalog.java`**
- `buildSnapshot()` 目前对单 platformId；改成对多个 platformId 分别建 snapshot，再 merge routes

**`RouteSignCorridorModel.java`**（`Builder.collectOccurrences()`）
- 目前用 `snapshot.getSelectedPlatformId()` 做唯一比对
- 改成接受 `Set<Long> selectedPlatformIds`，合并各平台的 occurrences
- `selectedStationId` 从多个平台的 owningStationId 推断（断言所有平台属于同一 station）

**`RouteSignCorridorLayout.java`**（`CurrentBand`）
- `platformName` 传入 customHeader（非空）或拼接所有平台名（如 「1 2 3 月台|Platforms 1 2 3」）
- Renderer 不需要改，已直接用 `masthead.getPlatformDisplayName()`

**收尾：**
- `CORRIDOR_SCHEMA_VERSION` 从 2 升到 3
- Forge 同步：`BlockRouteSignBase`, `PacketUpdateRouteSignConfig`, `ConfiguredSignAssetIndex`, `RouteAssetDependencyCatalog`, `RouteAssetProtocol`

---

### Task #4：「经 Via」/「环 Loop」文案

**改动极小，只涉及一个文件：`RouteSignCorridorLayout.java`**

当前状态（已确认代码）：
```java
// line 32
public static final String CONTINUES_VIA = "经由 %s %s|CONTINUES VIA %s %s";
// = "经由 {stationName} {platform}|CONTINUES VIA ..."

// lines 200-203, stopSeed()
final String display = appendToEachLanguage(RETURN, platform);
return new TokenSeed(DisplayToken.Kind.RETURN, display,
        platform.isEmpty() ? "RETURN" : "RETURN " + platform, stop, platform);
```

**改法 1：`CONTINUES_VIA` 格式（line 32）**

把 `"经由 %s %s|CONTINUES VIA %s %s"` 改为 `"%s 经|%s Via"`，使站名在前，「经/Via」作后缀指示符。

**改法 2：RETURN 分支加环线判断（`stopSeed()` lines 200~203）**

```java
// 在 RETURN 分支，检查 circularState
if (row.getCircularState() != RouteAssetRenderSnapshot.CircularState.NONE) {
    // 环线：用「环 Loop」替代「返回XX月台」
    return new TokenSeed(DisplayToken.Kind.RETURN, "环 Loop", "LOOP", stop, "");
}
final String display = appendToEachLanguage(RETURN, platform);
return new TokenSeed(DisplayToken.Kind.RETURN, display, ...);
```

`CircularState.CLOCKWISE` 和 `CircularState.ANTICLOCKWISE` 都属于非 NONE，两种方向均生效。

**收尾：**
- `CORRIDOR_SCHEMA_VERSION` 升版（与 Task #3 合并则升到 4）
- Forge 同步：`RouteSignCorridorLayout.java`

---

### Task #5：性能优化

已读源码确认，以下三处 bottleneck 真实存在：

**Finding #1：每帧 Snapshot 深拷贝**（`DestinationSignArrivalsClientCache.java:134-137`）

```java
// 当前：每次 request() 都执行，哪怕 generation 没变
this.results = Collections.unmodifiableMap(new TreeMap<>(results));
this.authoritativeKeys = Collections.unmodifiableSet(new TreeSet<>(authoritativeKeys));
```

修复：在 `request()` 里缓存上一个 `Snapshot`，若 `generation` 相同直接返回缓存。约 5 行改动，风险 low。

**Finding #2：每帧无条件重建 `Composition`**（`RenderDestinationSign.java:84`）

```java
composition = compose(prepared, rows, arrivals.getServerNowMillis(), Math.floorDiv(InitClient.getGameMillis(), 50));
```

`compose()` 每帧运行，而 phase/page 每秒一次、ETA 每 50 ms 一跳。修复：在 BlockEntity 侧缓存上次 `Composition` 及生成时的 `(generation, gameTick/20)` key，key 不变时直接复用。风险 medium（需谨慎处理 generation 失效）。

**Finding #3：每帧重建 `RouteAssetKey`**（`RenderDestinationSign.java:69-73`）

```java
key = RouteAssetCanonicalKeyFactory.destinationSign(Init.getWorldId(world), config.getSourceStationId(), ...);
```

`Init.getWorldId(world)` + 多次 String 拼接每帧执行。修复：在 BlockEntity 里缓存 key，config 不变时不重建。约 10 行改动，风险 low，效果最直接。

**建议实施顺序：** Finding #3（最简单）→ Finding #1（独立，低风险）→ Finding #2（最后，需要 cache invalidation 策略）。

---

## 剩余工作优先级建议

| 任务 | 规模 | 依赖 | 建议顺序 |
|------|------|------|----------|
| Task #4：经 Via / 环 Loop | 小（1 文件 < 15 行） | 无 | **先做**，风险最低 |
| Task #5 Finding #3：RouteAssetKey 缓存 | 小（~10 行） | 无 | 和 #4 一起 |
| Task #5 Finding #1：Snapshot 深拷贝 | 小（~5 行） | 无 | 和 #4 一起 |
| Task #2：多目的地 + Header | 大（~8 文件）| 无 | 第二批 |
| Task #3：多月台 + Header | 大（~7 文件）| 无 | Task #2 之后或并行 |
| Task #5 Finding #2：Composition 缓存 | 中（需 invalidation）| Task #2 完成后确认影响 | 最后 |

Task #2 和 Task #3 不共享业务文件，可并行开发，但都会改动 `RouteAssetProtocol.java` 的版本号，合并时注意只取一处统一递增。
