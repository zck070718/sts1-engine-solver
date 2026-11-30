# P9 药水档位：跳过 / 切换 / 按档生成动作

> 起因：user m00005（面板加跳过按钮）、m00180（切换按钮口径）、m00199（否决结转与强制喝药）、m00273（三条口径拍板）。
> 状态：**已实现并安装**（最新 jar 1,361,302 B，sha256 `60DAB23A491A2C76927E5C73B330684F4F9DF2464576251DA894370D7165B50F`，含 m00432 / m00467 / m00500 修订），待用户实机验收。

## 1. 决策记录（不可再翻）

| 来源 | 决策 | 结果 |
| --- | --- | --- |
| m00199 #1 | 跳过只省「本档还没花完的时间」，**不做预算结转** | 跳档后不重新分配份额，总耗时变短 |
| m00199 #2 | 不做改键；过时的 F8 文档要删/改 | 只做鼠标按钮；指导性文档已改，历史记录保留 |
| m00199 #3 | 档 0 的动作列表里**不出现**药水动作；档 i 的「喝药水」动作与档位数量一致；**不做强制层数喝药** | 配额随路径递减，展开阶段生效 |
| m00180 #2 | 跳过只能在计算中使用 | 非计算时按钮置灰 |
| m00180 #4 | 切换按钮要沿用原有的「暂停」接口风格；三态显示 | `showPlan(Result)` 是唯一换计划入口 |
| m00273 #1 | 部分解（用了 j<i 瓶）**显示无结果** | `mergeTier` 只收 `potionsUsed == limits[i]` |
| m00273 #2 | cell 模式跳「下一 rung 的第 0 档」 | `skipTier` 的 cellMode 分支直接 `rung++, tier=0` |
| m00273 #3 | 12 键顺序按方案 | 见第 4 节 |

## 2. 语义

### 2.1 跳过

| 项 | 定义 |
| --- | --- |
| 生效 | `quick != null && canSkipTier()`（未结束、档数 ≥2、当前不是最后一档）；**暂停/已停止**时也可用：跳过会先接回 `parked` 的搜索树再跳（m00500） |
| 一次点击 | 当前档保留已产出的最好线（作为该档部分解），丢弃 frontier，档位 +1，同一次调用里 `startTier()` |
| 时间 | 当前档剩余预算作废，不结转 |
| 连续点击 | 每按一次前进一档；最后一档再按 = `finishAll("skipped")`，下一帧走 `finishQuick()` |
| 暂停中 | **有效**（m00500 修订：先 `resumeParkedJob(0)` 接回暂停的树、不额外给预算，再跳当前档；见 §11） |
| cell 模式 | `rung++, tier=0`；rung 用尽即结束 |
| 深搜 | 无效 |

与「点计算停止」的区别：停止走 `requestStop()` → `pause("stopped")`，整条梯子保留可续；跳过只丢当前档，梯子继续。

### 2.2 切换

| 视图 | 标签 | 内容 |
| --- | --- | --- |
| 智能（-1） | `切换: 智能` | 各档合并后的 `best`（原行为） |
| 第 i 档 | `切换: 第i档` | `tierResult[i]`，且必须恰好 `i` 瓶 |

三态：无结果（`plan=null`，状态行「第i档（i 瓶）：无结果」）；未算完（该档当前最优 +「未算完」）；已收敛（该档最终结果）。

## 3. 实现清单

### 3.1 `search/PotionTieredSession.java`
- 新字段：`tierResult[]`、`tierConverged[]`、`skipped`（TreeSet）。
- 构造末尾按 `limits.length` 分配两个数组。
- `tierDone`/`cellDone` 在 `merge(r)` 后调 `mergeTier(tier, r)` 并置 `tierConverged[tier]=true`。
- 新方法：`mergeTier`（只收正好 `limits[i]` 瓶的线）、`skipTier`、`tiers/tierIndex/tierRunning/tierResult/tierConverged/tierSkipped/tierText`。
- `skipTier` 丢弃 frontier 前把 `current.nodes()/expansions()` 折进 `nodesDone/expansionsDone`（否则面板节点数会回退）。
- `finishAll` 两条日志各加 `skipped=`。

### 3.2 `search/QuickSession.java`
- `skipTier`（末档结束时同步 `best/finished`）、`canSkipTier`、档位查询透传、`tierText`。

### 3.3 `Gameplay.java`
- 字段：`tierViews`、`tierViewIdx`、`smartPlan`，内部类 `TierView`。
- `canSkipTier()` / `skipTier()` / `captureTierViews(job)` / `clearTierViews()` / `hasTierViews()` / `cycleTierView()` / `showTierView(idx)` / `tierViewLabel()` / `showPlan(Result)`。
- `finishQuick`：在 `quick = null` 之前 `captureTierViews(job)`；原 1591-1598 的 8 行赋值替换为 `smartPlan = r; if (tierViewIdx < 0) showPlan(r);`（玩家钉住的档不被抢回）。
- `tickQuick` 的运行分支：状态行加 `quick.tierText()`，并每片 `captureTierViews(quick)`。
- 清表点：`startQuickSolve`（新搜索/续算开始）、战斗结束、计算异常、新战斗开始（`combat detected` 的 else 分支）。
- `forcedUnsatisfied` 分支同时清 `smartPlan`。

### 3.4 `search/Legal.java` + `search/Solver.java`
- `Legal.actions()` 保留为 `actions(Integer.MAX_VALUE)` 的包装；新增 `actions(int potionQuotaLeft)`，配额为 0 时药水循环体一次都不进。
- `Solver.candidates(World)` 包装 `candidates(World,int)`。
- `Node` 新增 `int potionsUsed = -1`；根节点置 0；`expandAndRecord` 里 `child = parent + ("potion".equals(action.kind) ? 1 : 0)`，未知时退回 `Solver.potionUses(path)`。
- 展开处用 `potionQuota(node)` 计算剩余配额，**删除** P7 的 `withoutPotions()` 事后截断（原 Solver.java:5182-5187）。

### 3.5 `ui/PanelLayout.java` + `ui/Panel.java`
- `IDS`/`LABELS` 12 项（顺序 `solve,step,auto,seconds,nodes,pace,potion,growth,switch,skip,collapse,hide`）；`panelHeight` 自动从 5 行变 6 行（280 → 322 px）。
- `activate` 增加 `skip`/`switch`；`labelFor` 返回 `Gameplay.tierViewLabel()`。
- 新增 `enabledFor(i)`；`drawButton` 增加 `enabled` 重载（置灰不响应 hover）。
- `reportRect` 注释从「2 x 5」订正为「2 x 6」。

### 3.6 `probe/Probe.java`
- S64 的 `expected` 数组同步为 12 项（不改其它断言、不新增门禁）。

## 4. 面板布局（12 键，2 列 × 6 行）

| 行 | 左 | 右 |
| --- | --- | --- |
| 0 | 计算 | 执行一步 |
| 1 | 自动出牌 | 秒数 |
| 2 | 节点 | 节奏 |
| 3 | 药水 | 局外收益 |
| 4 | **切换: 智能 / 第i档** | **跳过** |
| 5 | 收起 | 隐藏 |

面板高度 64 + 6×42 + 6 = 322 px；1080p/mx1 底边 638，1080p/mx1.5 底边 327，768p/mx1 底边 326。

## 5. 文档清理（F5–F12 已于 2026-11-13 删除）

已改（指导性文档与注释）：`README.md`、`DESIGN.md`、`docs/LOGGING.md`、`docs/PLAN-P8.md`、`docs/JUDGMENT.md`(4 处)、`docs/PERF.md`(2)、`docs/SEARCH-OPTIONS.md`(2)、`docs/RUNMAP-PLAN.md`(4)、`docs/TESTING.md`(2)、`docs/REQUIREMENTS-ALIGNMENT.md`(5)；源码注释 `Gameplay/Solver/QuickSession/PlanCache/PanelLayout/Panel/Hud/DeepBudget/Statics/SolverMod/LongRun/Probe`。

**故意保留**：
- `SolverMod.java:23/43/427`：它们写的是「F5–F12 已删除」，是现状说明。
- `mirror/ClonePolicy.java` 4 处、`mirror/RenderState.java:21`：引用用户当时的原话（"cards turn black after F8"）。
- `docs/PLAN-BUGS.md`、`PLAN-WORKLOG.md`、`RELEASE-1.0.0.md`、各 sha256 串：历史记录。

## 6. 已知边界

1. 被跳过的档只有「部分解」；若该档正好用了 i 瓶，切换过去仍能看到它，但没有「未算完」之外的保证。
2. SL 之后档位视图丢失（`PlanCache` 只存智能结果）。
3. 缓存命中时不重建档位视图，切换按钮置灰。
4. 玩家钉住某档时，`finishQuick` 的收尾文案仍描述智能结果，档位标签正确。
5. 档位名额由 `tierCount` 决定（药水槽位、可用瓶数、预算），与旧版一致。

## 7. 回滚

- 面板：`IDS`/`LABELS` 回退到 10 项，`activate` 删两个分支，`drawButton` 的 `enabled` 传 `true`。
- 跳过：删 `skipTier` 调用点即可；`PotionTieredSession.skipTier` 留着无害。
- 切换：`finishQuick` 恢复 `showPlan(r)`。
- 算法：`Session.maxPotionUses` 保持 `Integer.MAX_VALUE` 即旧路径（`potionQuota` 直接返回 MAX）。

## 8. 待用户实测

1. 三档战斗：点跳过 → 状态行「药水档 2/3（1 瓶）· 已跳过 1 档」。
2. 跑完后点切换：智能 → 第1档 → 第2档 → 第3档 → 智能，第 1 档的答案必须 0 瓶。
3. 12 键全部可点，跳过/切换在非计算时置灰。
4. 日志 grep `potion tier: skip` / `potion tiers: tiers=` 能看到 `skipped=[…]`。
5. **暂停后跳过**（m00500）：算到第 1 档一半点「停止」→ 面板仍可点「跳过」→ 按一下应「第 1 档保留当前最优，直接开始第 2 档」；日志 `quick skip (m00500): adopted the paused job without a new budget round`。
6. **切到算过的档**（m00500）：第 1 档算过（含暂停）后点「切换」，第 1 档必须能看到那条线并标「未算完，当前最优」（若已收敛则无此标记）。
7. **切回智能**（m00500）：钉在第 3 档时点「切换」回到智能，路线标题必须变回智能结果，而不是留着第 3 档的标题。


## 9. 修订：m00432 两个按钮全灰（已修，jar 1,360,629 B / sha256 `23F2CAFF…4B84`）

**现象**（user m00432）：计算中「跳过」置灰不可点；「切换」置灰不可点。

**根因**：档位查询与跳过只接了 `QuickSession.session`，而它只在 `narrowDeep`（Boss / ≥200 HP 的窄深搜）时才存在；普通战斗走 `Solver.PortfolioSession`，档位梯子藏在它的私有 `current`（`PotionTieredSession`）里。于是普通战斗里 `tiers()` 恒为 0、`canSkipTier()` 恒为 false ⇒ 两个按钮都置灰；`captureTierViews` 拿到 0 档直接返回，`hasTierViews()` 恒 false ⇒ 切换永远不可点。narrowDeep 战斗本可用，但实测样本是普通战斗。

**改法**：
- `PotionTieredSession` 新增 `canSkipTier()`（与 `skipTier()` 同一组前置判据：未结束、未暂停、未请求停止、档数 >1、有在跑的档）。
- `Solver.PortfolioSession` 新增 `tiers/tierIndex/tierRunning/tierResult/tierConverged/tierSkipped/tierText/canSkipTier/skipTier` 全部转发给 `current`；`skipTier()` 在最后一档被跳过时把自身 `finished` 置真，下一帧 `advance()` 正常收尾（`QuickSession` 取 `portfolio.result()`）。
- `QuickSession` 的 `skipTier/canSkipTier/tiers/tierIndex/tierRunning/tierResult/tierConverged/tierSkipped/tierText` 改为「先 `session`，否则 `portfolio`」双路。
- `Gameplay.captureTierViews`：`n <= 1` 时清空档位表（无可用药水的战斗只剩一档，切换按钮保持置灰，不再给一个无意义的「第1档」）。

**代价**：每帧多 0 个对象（纯转发调用）；每片 `captureTierViews` 仍是 O(档数≤6) 的指针拷贝。
**风险**：`PortfolioSession.skipTier` 在最后一档会直接结束整个任务（与 narrowDeep 路径一致）；暂停中仍不可跳过（需先「计算」续算）。
**影响**：普通战斗现在也会出现「药水档 i/N」状态行与两档按钮；无药水战斗两键置灰（正确）。
## 10. 修订：按钮分布（user m00467）

按用户给的草图调整两行：第 3 行「药水 | 局外收益」，第 4 行「切换 | 跳过」（原为 药水|跳过、切换|局外收益）。只换 `PanelLayout.IDS`/`LABELS` 的顺序，`Panel.activate` 按 id 分派、`enabledFor` 按 id 判断，与下标无关；`Probe` S64 的 `expected` 同步。复建 BUILD OK 1,360,633 B / `INSTALL OK`（sha256 `B6EF7573…CAEE2`）。

## 11. 修订：m00500 三个 bug（已修，jar 1,361,302 B / sha256 `60DAB23A…B50F`）

### 11.1 暂停后按「跳过」不生效，只显示「没有可跳过的档位」

**原来怎样**：暂停走 `tickQuick` 的 `pause("stopped")` → 下一帧 `finishQuick()`，后者把 `quick = null`、整棵树移进 `parked`。而 `canSkipTier()` 判的是 `quick != null && quick.canSkipTier()`，`skipTier()` 开头也是 `if (quick == null) return;` ⇒ 暂停之后按钮恒灰、按键恒被拒。用户的期望是「跳过 = 不要这一档了，接着算后面」，暂停正是他想跳过的时刻。

**改后怎样**：
- 新私有方法 `Gameplay.resumeParkedJob(long extraMs)`：把 `parked` 按 m00448 的全部前置判据接回成 `quick`（`canResumeParked`、`job.resume`、重建 `quickCacheKey/quickBefore/quickView/quickStartedAt`、清预览）。`startQuickSolve` 的续算分支改为调用它，行为不变。
- `canSkipTier()`：`quick != null` 走原路；否则 `parked != null && !finished && parked.canSkipTier() && inFight() && parkedPlayer == player && boardStamp 相同`。
- `skipTier()`：`quick == null && parked != null` 时先 `resumeParkedJob(0L)`（不给新一轮预算——被跳过档没花完的时间就是全部余量），接不上则 `releaseParked` 并提示「局面已变化」；仍无 `quick` 则提示「先点计算」。
- `PotionTieredSession.skipTier()` 自己清暂停：`idle = now - pausedAt` 补回 `startedAt`、`paused=false`、`stopRequested=false`；`QuickSession.skipTier()` 亦步亦趋（否则 `PortfolioSession.advance` 每片转发 `stopRequested`，新档第一片就被停掉）。

**实战例子**：三档战斗算到第 1 档一半按「停止」→ 面板「已停止」、按钮仍可点「跳过」→ 按一下：树接回、第 1 档保留当前最优、直接进第 2 档开始算，日志 `quick skip (m00500): adopted the paused job without a new budget round`。

### 11.2 第一档算过、暂停也有最优线，切到第 1 档却显示无结果

**原来怎样**：`tierResult[i]` 只由 `mergeTier` 写，而 `mergeTier` 只在 `tierDone/cellDone/skipTier` 时调用。暂停的档永远走不到 `tierDone` ⇒ 数组里是 null ⇒ 切换显示「无结果」，尽管 `current.result()` 里明明有暂停线。

**改后怎样**：`tierResult(i)` 在已合并结果为空时回落到「正在跑/暂停的正是这一档 ⇒ 返回 `current.result()`」；面板对这一档标「未算完，当前最优」，并在 `potionsUsed != i` 时补「用药水 j 瓶」（部分解可能少于档位允许的瓶数，不冒充最终答案）。

### 11.3 切回「智能」标题仍停在第三档

**原来怎样**：面板画的是 `Hud.set()` 缓存的那份 List，不是每帧重算 `Gameplay.lines()`；`showTierView(-1)` 只改 `status` 就 return，缓存没刷新。

**改后怎样**：该分支补 `Hud.set(lines())`。其余分支本来就会重发布，未动。

**代价**：`resumeParkedJob` 复用已有续算路径（一次 `Digest.ofCurrent` + 一次 `RenderState/ViewState.capture`，与点「计算」续算同价）；`tierResult` 的回落是一次空引用判断，无分配；`Hud.set` 只在切视图时多刷一次。
**风险**：暂停中跳过不额外给预算，若剩余时间很少，新档只能算个开头（行为正确，但可能显得「跳过去也没算多少」）；暂停树的 `boardStamp` 一变化就拒绝接回（提示局面已变化，需重新计算）；`tierResult` 回落的线是「部分解」，面板文案已标注，但用户仍可能拿它当最终答案看。
**影响**：面板不再出现「暂停后跳过无反应」；第 1 档有暂停线时切换可见；切回智能标题跟着变；无药水战斗两键仍置灰。

## 12. 修订：m00711 跳过三 bug + 重算 + 复制计划 + 14 键（已实现安装，jar 1,366,840 B / sha256 `300EC82F…05CA1`）

用户 m00711 报三条：①计算中按「跳过」提示「没在算」；②钉在某档后按「跳过」，面板显示已经算完，实际还能继续，再点「计算」却没反应；③SL 之后仍给出算了一半的「当前最优」，且计算无效。规则（m00711）：**计算中跳过 = 立即开算下一档；停止时跳过 = 先排队，等点「计算」再算下一档**。m00825 全盘批准，m00853 选定复制计划为「B：纯文本，不做 JSON」。

### 12.1 根因（solver.log 12:04:40–12:05:21 段逐行对齐）

- **A（主因）**：`Solver.java:5952 PortfolioSession.skipTier()` 的 javadoc 写「true = 梯子走完」，实现却**无条件 return true**（只在 `current.skipTier()` 为真时才置 `finished`）。`QuickSession.java:407` 写 `ended = portfolio.skipTier()` ⇒ 普通战斗任何一次跳过都被判成「整个任务结束」⇒ `QuickSession` 置 `finished` ⇒ 下一帧 `tickQuick` 直接 `finishQuick()`，刚新建的第 2 档从未 `advance`。日志：`potion tier: skip from=0 to=1` 与 `plan cache: stored a converged answer`、`reason=stopped` 同一毫秒；此后 10+ 次 `plan cache: hit`，再无 `quick search: started`。
- **B（缓存污染）**：`finishQuick` 只判 `!wasPaused || snapshotAnswer`，`reason=stopped`、`complete=false` 也按「converged answer」入 `PlanCache`；命中分支只 `return` 不建 `quick`。⇒ 问题②的「点了计算没反应」与问题③的「SL 后还是半截答案」。
- **C（档位钉住）**：`finishQuick` 只在 `tierViewIdx < 0` 时 `showPlan(r)`；跳过前按过「切换」就停在旧档的计划，看上去「已经算完」。
- **D（语义不符）**：停止态跳过会 `resumeParkedJob(0)` 立刻续算（m00500 旧语义），与 m00711 的「等点计算」相反。
- **撤回**：不是按钮判据错、不是 `tiers()` 取不到（m00432 已修）、不是面板没刷新（`Hud.set` 都在）。

### 12.2 改法

1. **A**：`PortfolioSession.skipTier()` 末尾改 `return this.finished;`；`QuickSession` 改 `ended = portfolio.skipTier() && portfolio.finished()`。
2. **C（缓存只收真终局）**：`Solver.Result` 新增 `public boolean terminal`；`PotionTieredSession` 新增 `endWhy`（`finishAll` 记录 why），`finishAll` 里 `best.terminal = !"skipped".equals(why)`；`PortfolioSession/QuickSession` 转发 `endWhy()`。`finishQuick` 只在 `!wasPaused && r.terminal` 时 `PlanCache.put`（**半截快照一律不入缓存**，撤销 B223 的 snapshot 通道）；`cacheFits` 直接拒绝 `!terminal` 条目（旧条目也不再冒充答案）。**（本条已被 §13 取代：完整线仍可入缓存，按 final/snapshot 区分。）**
3. **B（停止态跳过 = 排队）**：`Gameplay` 新增 `tierSkipArmed`（待跳次数）与 `tierSkipBase`（从第几档起算）。无任务时按「跳过」只记一笔并写状态行「已记下：下次「计算」从 i/N 档开始」，**不启动搜索**；`startQuickSolve` 在建好 `QuickSession` 后调 `applyArmedTierSkips(job)`（内部先 `advance(4)` 把梯子建出来，再逐档跳，**只有真的跳成功才递减**，剩余留到下一帧）；续算分支同样应用。
4. **D**：删掉 m00500 的「按跳过就接回暂停树立刻算」，改为排队；`canSkipTier` 认排队态（含「一档都没算过也能预排」，D2），`tierIndexNow()` 从 `quick → parked → tierViews` 反推基准档。
5. **切换视图**：`skipTier`（计算中）先 `tierViewIdx = -1` 回智能，再跳、再 `captureTierViews`、`showPlan(quick.result())`；结束走 `finishQuick`，状态行给「药水档已全部跳过：已算部分的最优，未算完；点「计算」重新搜索」。
6. **清零时机（D4）**：`releaseParked`、新战斗入口、`tierSkipArmed` 应用完、按「重算」、按「计算」检测到 digest 变化。换层/换药水/战斗结束/读档都会经过其中之一。
7. **重算键**（D7）：`Gameplay.recompute()` 删当前 key 的 `PlanCache` 条目、清 `cacheShownKey`、`releaseParked("重算")`（否则续算分支抢先）、清排队跳过，然后 `startQuickSolve()`；有任务在跑时置灰（`canRecompute`）。
8. **复制计划**（m00853，方案 B）：新增 `search/PlanClipboard.java`。文本 = 表头（【STS1 战斗求解器】A20·角色·层·回合 / 敌人（血量格挡）/ 我方（HP 能量格挡手牌）/ 药水栏 / 药水档（`tierText` + 视图）/ 结论 / 耗时·节点·是否算完 / 「计划：」）+ `Gameplay.route()` 的同一份 `RouteRow`（`PlanClipboard.routeText` 逐行「title + 两空格 + stats」，每步一行，当前步标 ▶）+ 页脚「— sts1-engine-solver · 时间戳」。`LIMIT=12000` 字符截尾；AWT 剪贴板失败则写 `Log.dir()` 下 `clipboard-yyyyMMdd-HHmmss.txt` 并把路径回填状态行；按钮闪「已复制」1.5s（`copyFlashUntil`）。**不做 JSON**，未算完/重放不通过也照常可复制（表头写「未算完（当前最优）」）。
9. **14 键（2×7，偶数）**：row1 计算|执行一步，row2 自动出牌|秒数，row3 节点|节奏，row4 药水|局外收益，row5 切换|跳过，row6 重算|复制计划，row7 收起|隐藏。`PanelLayout.IDS/LABELS`、`Probe` S64 `expected` 同步；排队时「跳过」标签显示「跳过+N」（封顶 +9）。

### 12.3 代价

- 每帧：`canSkipTier` 多一次 `tierCountNow/tierIndexNow`（≤6 次数组读，无分配）；`labelFor` 多一次 `skipArmedCount`。
- 建任务时：`applyArmedTierSkips` 会多跑一片 4ms 的 `advance`（原本也要在第一帧跑），仅在排队时才发生。
- 内存：`Gameplay` 两个 int + 一个 long；`Result` 一个 boolean；`endWhy` 一个字符串引用。
- 复制：拼一次 `StringBuilder`（≤12k 字符）+ 一次剪贴板写入，只在按键时。

### 12.4 风险

- 排队跳过只在「同一场战斗、同一局面」有效；换层/换药水/读档会清零（D4），玩家需要重新按。
- `terminal` 依赖 `finishAll` 被调用：若某条异常路径直接结束而不走 `finishAll`，该答案不入缓存（宁可重算，不给半截）。已知边界：`search.potionTiers=off` 时单档梯子仍走 `finishAll("tiers")`，缓存正常。
- **（已被 §13 取代）** SL 之后**不再**回放任何半截答案：必须点「计算」（或「重算」）重新搜索，首屏比旧版慢，但不会给出误导性路线。
- 复制计划依赖 AWT 剪贴板；无头/受限环境回退到文件（路径在状态行）。
- 14 键让面板高度 7 行（约 +42px）；1080p 下仍完整可见，720p 下与路线区更挤。

### 12.5 对 mod 的影响

- 面板：14 键、跳过排队提示、「重算」「复制计划」两键；跳跃语义改变（停止中不再自动开算）。
- 自动出牌：无变化（仍只吃 `plan`）。
- 搜索结果：缓存只收终局 ⇒ SL/重启后必须重算；跳过仍保留本档 partial 作为该档答案（D5）。
- 其它 mod：未新增反射点；`PlanClipboard` 只用 AWT。

### 12.6 待实测

1. 计算中点「跳过」：应立即进入下一档并继续算（日志 `quick skip` 后紧跟新档 `potion tier: start tier=…`）。
2. 停止后点两次「跳过」：标签变「跳过+2」，状态行说「下次计算从 3/N 档开始」；点「计算」后直接从该档开算。
3. 跳过到最后一档再按：提示「已经是最后一档」，不再排队。
4. 钉在第 2 档时点「跳过」：视图回智能，不再停在旧档。
5. 算一半按停止 → 点「计算」：状态行是「未算完，已保留现场」；SL 后点「计算」必须重新搜（日志无 `plan cache: hit`）。
6. 「重算」：应删缓存并立即开搜；计算中该键置灰。
7. 「复制计划」：剪贴板文本含表头/药水档/计划与 ▶ 当前步；无剪贴板时状态行给文件路径。
8. 日志 grep `plan cache (B226)` 能看到 stored / not stored 及 why。

### 12.7 回滚

- 跳过语义：`QuickSession` 的 `ended` 改回 `portfolio.skipTier()`、`skipTier` 恢复 m00500 的接回逻辑。

## 13. 修订：m01039/m01077 SL 后先给 SL 前的分档结果（已实现安装，jar 1,368,627 B / sha256 `FCFE0890…EAEF6`）

用户 m01039 纠正上一版判据：**「半截答案」只指世界线没有打到战斗结束**，不是「梯子没算完」。SL 之后应当**先给 SL 前已有的分档结果**（智能 = 已算完各档的最优，切换可看各档），**第二次点「计算」才重算**。m01077 补充第 5 点：同一局面多次 SL，只要没按过「重算」、也没在看过 SL 前计划之后再按「计算」，就一直显示同一份 SL 前计划。

⇒ **§12.2 第 2 条「半截快照一律不入缓存（撤销 B223 的 snapshot 通道）」与 §12.4 第三条「SL 之后不再回放任何半截答案」已被本节取代**，其余（跳过语义、排队、重算键、复制计划、14 键）不变。

### 13.1 判据（三层分离）

- **线是否完整** = `Result.win || Result.lineFinished`（B44：走到胜利或死亡）——**是不是答案**的唯一判据。
- **梯子是否走完** = `Result.terminal`（B226 引入）——只决定「要不要重算」：final 常驻缓存，snapshot 显示一次即消费。
- **某一档是否收敛** = `QuickSession.tierConverged(i)`——只影响文案（「未算完，当前最优」）。

### 13.2 改法（4 个文件）

1. `search/Solver.java`：新增 `public static Result bestOf(Result[])`（直接复用包内 `better`，不复制排序逻辑）。
2. `search/PlanCache.java`：条目由单个 `Result` 改为 `Run{smart, Result[] tiers, boolean[] done, boolean[] skipped, boolean snapshot, WeakReference<Object> shownFor}`；新增 `takeRun(key)`（计 hit/miss）/ `getRun(key)`（不计）/ `putRun(key, run)`；`get` 仍返回 `smart`，`put` 保留为「单答案」包装；`retain/remove/clear/size/hits/misses` 不变。`hasAnswer()` 允许 `smart == null`（只有个别档有解）。
3. `Gameplay.java`：
   - 删 `cacheShownKey`（全局「已显示过」改为 `Run.shownFor` 记录**当时的玩家对象**）。
   - 新增 `answerable(Result)`（`!plan.isEmpty() && (win || lineFinished)`）与 `restoreTierViews(Run)`（≤1 档则清空并 `tierViewIdx = -1`）。
   - `finishQuick`：按档收集 `tierRs/tierDone/tierSkipped`；`best = answerable(r) ? r : Solver.bestOf(tierRs)`；`!wasPaused && r.terminal` → final 条目，`best != null` → snapshot 条目，**一条完整线都没有 → 不存**（B226 的教训是「梯子被停止」本身被当成半截答案）。
   - `startQuickSolve` 命中分支：读 `Run` → 若 `snapshot && shownFor.get() == AbstractDungeon.player` 则消费条目并重搜；否则 `restoreTierViews(run)`、`smartPlan = run.smart`、`showPlan(run.smart)`、`run.shownFor = new WeakReference<>(AbstractDungeon.player)`、状态行「SL 前的分档结果（智能 = 已算完各档的最优，未重新搜索）· 再点「计算」重算」；`smart` 为空时改「智能没有完整解，点「切换」看各档」。`cacheFits` 用 `run.snapshot` 决定是否放行非 terminal 条目；自动出牌要求 `run.smart.planVerified`。
   - `cacheFits(Result, boolean allowSnapshot)` 重载：`cacheFits(cached)` = `allowSnapshot=false`（门禁测试口径不变）。
   - `tierLine()`：无任务但有 `tierViews`（缓存态）显示「药水档 N 档（SL 前缓存）· 视图 智能/第 i 档」。
   - `solveLive` 的 `PlanCache.put`：只在 `win || lineFinished` 时存。
4. 未改：`PotionTieredSession` / `QuickSession` / `PortfolioSession` / `Panel` / `PanelLayout` / `Probe`——按钮、档位采集、跳过语义都不动。

### 13.3 用户可见行为

- SL 后第一次点「计算」：立即显示 SL 前的 智能 + 各档表；状态行标注「未重新搜索 · 再点计算重算」；「切换」可用。
- 同一局面再点一次「计算」：消费快照 → 真搜索（第 0 档起）。
- 再 SL、未点过重算/第二次计算：仍显示同一份 SL 前分档结果（新玩家对象 ⇒ `shownFor` 不匹配）。
- 按「重算」：删条目 + 清续算树 + 立刻搜索。
- 停止（非 SL）后点「计算」：走续算分支（缓存判断之前），行为不变。
- 线打到胜利或死亡：可入缓存；只打到中途的线：不入缓存，SL 后没有可回放的东西。
- 只有部分档有完整线：智能 = 这些档的最优；其余档切过去显示「无结果」，仍可再点计算重算。

### 13.4 已知取舍

- 停止那一刻面板显示的仍是「当前最优（未算完）」（m00448 语义不动），但**它不入缓存**；SL 后显示的是完整线里的最优，可能与停止时屏幕上的那条不同。这是「半截答案只指线没打完」的直接结果。
- `Run` 每条约 n 个引用（n = 档数 ≤ 6），上限 64 条，不做深拷贝。
- 快照被消费（同一玩家第二次计算）后不可恢复；要再看只能重算一次。
- 死亡线也是答案（B44），所以「必输」的分档结果同样会被回放——这正是「SL 前给过什么就回放什么」。

### 13.5 代价

- 每帧：只有按键帧多一次 `PlanCache.takeRun`（64 条 Map 查找）；`tierLine` 多一次数组长度判断。
- 一次命中：复制 n 个结果引用 + n×3 个布尔数组（≤6 档，忽略不计）。
- 无新增线程、无磁盘 IO、无新反射点。

### 13.6 风险

- `shownFor` 用弱引用：SL 后旧玩家被 GC 也无碍（`get() == null` ⇒ 不等于当前玩家 ⇒ 重新显示）。
- 若某些 SL 路径复用同一个 `AbstractPlayer` 实例（当前观察是新建），第二次 SL 会被误判为「已显示」→ 需重算一次；届时把 `shownFor` 换成「战斗实例 id + 回合 + 手牌 digest」即可，不影响其它逻辑。
- 状态行文案变长约 40 字；720p 下与 14 键面板同屏略挤，已按单行显示。
- 旧 build 存下的条目没有 `lineFinished` 语义，但缓存只在内存、重启即空，无需迁移。

### 13.7 对 mod 的影响

- 面板：SL 后首屏**立刻**有计划与档位表，不再空白重算；状态行多一条「SL 前」标注；按钮集合与置灰规则不变。
- 自动出牌：命中快照时要求 `planVerified` 才起自动；其余不变。
- 搜索结果：SL 复用旧结果（省一次完整搜索），第二次计算才付全额预算。
- 其它 mod：无新增补丁点、无反射、无文件写入。

### 13.8 待实测

1. 算到一半按停止 → SL → 点「计算」：应立即出现 SL 前的计划与「药水档 N 档（SL 前缓存）」，日志见 `plan cache (B227): stored a tier snapshot` 后 `solve: cache hit … snapshot=true`。
2. 紧接着再点「计算」：日志见 `the snapshot was already shown on this board; consumed it and searching again`，随后是真搜索（`quick search: started`）。
3. 看完计划后再 SL：仍显示同一份分档结果（不是「无结果」）。
4. 按「重算」：不显示旧结果，直接开搜。
5. 只有第 1 档算完就停止 → SL → 计算：智能显示第 1 档的最优；切到第 2 档显示「无结果」。
6. 一条完整线都没有（只算到中途就停止）→ SL → 计算：不应有缓存命中，必须重算。
7. 非 SL 的「停止 → 计算」：仍是续算（状态行「已保留现场」），没有被快照抢走。
8. 日志 grep `plan cache (B227)`：stored final / stored a tier snapshot / not stored -- no complete line 三种。

### 13.9 回滚

- 缓存：`finishQuick` 恢复 `!wasPaused && r.terminal` 单条 `PlanCache.put`；`startQuickSolve` 恢复 `PlanCache.get` + `pausedSnapshot` 单答案分支；删 `restoreTierViews/answerable/bestOf`。
- 字段：删 `Run`、`PlanCache` 恢复 `Result` 值类型即可（`get/put/remove/retain` 签名保留，调用点少）。
- 面板：`tierLine()` 去掉缓存分支。

- 缓存：`finishQuick` 改回 `(!wasPaused || snapshotAnswer)`、`cacheFits` 删 `terminal` 判断。
- 两键：`IDS/LABELS` 删 `recompute`/`copy`，`Panel.activate`/`enabledFor` 删两分支，`Probe` S64 回 12 项。


## 14. B228：不限哨兵穿透档位 + resume 抬节点上限（user m01320 / m01352 / m01454 / m01470，2026-11-30）

**目的**：修「三奴隶贩子算完后第 2/3 档没有计划」。不是没保存，是档 1/2 根本没启动。

**原来怎样**：面板「秒数=不限」以哨兵 `DeepBudget.UNLIMITED = 1e9` 表示；`startTier()` 却按份额乘法把它变成 `0.4 × 1e9 = 4e8`。下游 `Solver.widenToNextRung()` 用 `unlimited(budgetMs)` 判断「末段加宽梁免节点上限」，4e8 判假 ⇒ 末段被套 B171 的 2× 窄档上限；走满即 `reason=nodes` 暂停；`advance()` 把单档暂停当成整个任务暂停，档 1/2 从未 `startTier`；`resume()` 又不抬 `maxNodes`，再点「计算」原地撞墙。

**改后怎样**：
1. `PotionTieredSession.startTier()`：`long b = DeepBudget.unlimited(this.budgetMs) ? DeepBudget.UNLIMITED : max(300, min(share * budget, left));`
2. `PotionTieredSession.startCell()`：同样处理（cell 模式虽然不设节点上限，但时间份额也不应稀释哨兵）。
3. `Solver.Session.resume(long extraMs)`：追加
   ```java
   if (this.maxNodes > 0 && this.nodes >= this.maxNodes) {
       int slice = Math.max(20000, this.maxNodes - this.nodesAtRungStart);
       this.maxNodes = this.nodes + slice;
       this.nodeBudget = this.maxNodes;
       Log.info("resume (m00448): node wall lifted cap=+" + slice + " maxNodes=" + this.maxNodes);
   }
   ```
   位置：清完 `paused/done` 与 `budgetMs` 之后、`parkedCapMs` 复位之前。

**实战例子**：三奴隶贩子（A20，P 63/66）。改前：18:58 定 cap=113,022 → 19:03 末段 4/4 得 `maxNodes=395,577` → 19:05 走满暂停 → 档 1/2 无结果。改后：档 0 末段 `noCap=true`、`maxNodes=0`，跑到自然收敛后 `startTier(1)`、`startTier(2)`，三档各有结果。

**代价 / 风险 / 影响**：见 `PLAN-BUGS.md` B228。要点：不限时单档可很久（玩家可用「跳过」或改秒数）；proven 短路保持原样；不改 UI 与缓存键。

**回滚**：删除上述三处改动即可恢复 1.0.22 行为（档位再次被 4e8 截断）。


## 15. 暂停中跳过：原地跳档、保持暂停（B229，user m01680 / m01692）

**目的**：跳过按钮在「已停止（保留现场）」状态下不再销毁搜索结果——它把药水阶梯往前挪一档，任务仍然暂停，只有「计算」才真正开算（user m01680 的原话诉求）。

**原来怎样**：`Gameplay.skipTier()` 在 `quick==null && parked!=null` 时按 D4 直接 `releaseParked()`，整棵暂停树（含 `tierResult[0..]`）被销毁，只留下一个「按了几次」的计数器；下一次「计算」`clearTierViews()` 清空视图表并从头建任务，排队计数又把新任务的档 0/1 瞬间跳掉。结果：跳过过的档永远显示「无结果（已跳过，未计算）」，且按一次只前进一档（相对旧 base 计数）。

**改后怎样**：
1. `PotionTieredSession.skipTier(boolean hold)` / `skipTierHolding()`：复用现有 unpause→merge 部分最优→`tier+1`→`startTier()`（cell 模式 `startCell()`），末尾 `pause("hold")` 把新档立刻挂起；阶梯走完仍返回 true。
2. `Solver.PortfolioSession.skipTier(boolean hold)`：转发给内层阶梯。
3. `QuickSession.skipTier0(boolean hold)` / `skipTierHolding()`：沿用 m00500 的 idle 归还，hold 时收尾恢复 `paused/pausedAt`，日志 `quick skip (held): tier=N still paused`。
4. `Gameplay.skipTier()`：`parked` 分支调 `parked.skipTierHolding()`，`captureTierViews(parked)`，状态「已跳到第N档（仍暂停 · 点「计算」继续）」；`parked` 保持不释放。阶梯真的走完才 `releaseParked`。
5. `applyArmedTierSkips()`：排队跳过按绝对档号 `want = tierSkipBase + tierSkipArmed` 执行，直到 `job.tierIndex() >= want`（修 20:52:40 那次「按一次只到第 1 档」）。

**实战例子**（三档）：第 1 档算 2 分钟有最优 → 点「计算」暂停 → 树进 `parked`，状态「已停止（保留现场）」→ 点「跳过」→ 状态「已跳到药水档 2/3（1 瓶）（仍暂停 · 点「计算」继续）」，第 1 档结果不变 → 再点「跳过」→ 第 3 档 → 点「计算」从第 3 档继续，不重开、不清表。

**回滚**：恢复 `Gameplay.skipTier()` 的 `releaseParked` 分支、删除三个 `skipTierHolding` 与 `hold` 参数即可（搜索层无持久状态变更）。


## 16. B230：按瓶数留档 + 每档快照 + 如实文案（user m01910 / m01971 / m01989 / m01999，2026-11-30）

- **目的**：只要某一档算过（算完或算到一半），「切换」过去都必须有那一段时间的最优解；恰好 N 瓶的线没有就如实说没有，不许拿低档线顶替，也不许把「没有恰好 N 瓶」写成「无结果（已跳过，未计算）」。
- **原来怎样**：`Session` 只有全局 best ⇒ `mergeTier` 的精确瓶数规则把每档的答案全拒收（`converged=true / result=null`）；`result()` 只在 finish 时存在 ⇒ 运行中/跳过的档没有快照；`startQuickSolve` 无条件清视图表，只有缓存命中才恢复。
- **改后怎样**：`bestExact[]` 按瓶数留最优节点；`buildResult(node,...)` 可对任意节点生成答案；`liveSnapshot()` 给暂停/跳过用；每档 `tierExplored` 记节点数；`showTierView` 六态文案（正在算／已暂停／前档证优未算／算过没找到／跳过没算过／还没开始）。
- **实战例子**：第 1 档（0 瓶）算到一半 → 切换显示「第1档（0 瓶）：…（第1档 · 未算完，当时最优：恰好 0 瓶）」；第 2 档算完但最优线只用 0 瓶 → 显示「算过 N 节点，没找到恰好 1 瓶的线」，不再显示第 1 档的线。
- **回滚**：撤销 `bestExact/bestForPotions/resultForPotions/liveSnapshot/buildResult(node,...)`、`tierExplored`/`tierMergedResult`、`Gameplay` 的 TierView 新字段与 `showTierView` 六态文案即可回到 1.0.24 行为；无持久化格式变化（PlanCache 序列化不受影响）。
- **边界**：proven 短路仍在（档 0 零掉血证优 ⇒ 后档不跑，文案写明原因）；`bestExact` 只记「搜索实际展开过的节点」，被 beam 剪掉的线本就不存在。
