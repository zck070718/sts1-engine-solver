# PLAN-P8 — 实机三件反馈（停/续、药水逐瓶、结束回合闸门）

> 入口：用户 m00005（2026-11-29）三条实机反馈；裁决 m00445/m00448；澄清 m00518。
> 详细根因与改法见 `PLAN-BUGS.md ## B220`；总表见 `PLAN.md`。每个任务 ≤0.5 天，带文件/验收/估时。
> 口径：**用户自己实机验收，不跑 tools/run.ps1**；构建与安装可做。

## 状态表

| 任务 | 内容 | 状态 | 文件 |
| --- | --- | --- | --- |
| P8-1 | 停止 = 暂停（保留现场），再点「计算」续算一整份预算；停止时仍给出**已打完**的最优世界线 | ✅ 已实现，jar 已构建，待安装/实机 | Solver / PotionTieredSession / QuickSession / Gameplay |
| P8-2 | 药水逐瓶三态（智能/强制/禁用）+ 面板弹层；强制不满足按无解 | ✅ 已实现，jar 已构建，待安装/实机 | 新增 PotionPolicy、Limits、Legal、Solver、Gameplay、Panel、PanelLayout |
| P8-3 | 删除结束回合的血量/风险闸门（自动模式不再 STOP），只留状态行与日志；加闩锁诊断 | ✅ 已实现，jar 已构建，待安装/实机 | Gameplay |
| P8-4 | 缓存释放：点「计算」时局面已变则只保留当前局面的计划缓存（SL 同 digest 保留）；停放现场加空闲 TTL | ✅ 已实现，jar 已构建，待安装/实机 | PlanCache / Gameplay / Limits |
| P8-5 | B221：停止后再点「计算」真正续算（校准后移 + 静态布局指纹） | ✅ 已实现并安装 | Gameplay / Statics / World |
| P8-6 | B222：药水策略参与搜索（停放标签 + FORCE 优先） | ✅ 已实现并安装 | Gameplay / PotionTieredSession |
| P8-7 | B223（user m01156/m01260）：SL 后拿回 SL 前的**已打完战斗**的快照答案，且只显示一次，再点必重算 | ✅ 已实现并安装（jar 1,356,172 B），待实机 | Gameplay / PlanCache |

## P8-1 停止与续算

- **目的**：停止后不必先出牌改局面才能再算；停止时看到的是**走完整场战斗**的那条线（用户 m00518 的澄清：没打完的世界线不能当解法给出，打完的照旧给）。
- **原来怎样**：stopQuickSolve → `Session.microStep` 置 `reason="stopped"` → `finish()` 收尾并 `finished=true` → `finishQuick` 把结果**无条件写 PlanCache**、`quick=null` 丢掉树 ⇒ 再点「计算」命中缓存（「缓存命中（未重新搜索）」），只有出牌改变 digest 才会重算。
- **改后怎样**：
  - `Session.finish(boolean complete)`：`complete=false` 时仍生成快照 Result（含 deepestPath 替换与 `finishLine` 补到战斗结束），但**不置 finished**，改置 `paused` 并记 `pausedAt`、`result.pausedSnapshot=true`。
  - `Session.converged()` = 前沿跑干 / 已证胜 / 层数上限 —— 只有这三种才算「算完」；stop/time/nodes 都是暂停。
  - `Session.resume(extra)`：清 done/stopRequested、把暂停期间的墙钟还回 `startedAt`、`budgetMs += extra`、余下每档 `rungDeadlines[i] += extra`、重置停放池预算。
  - `PotionTieredSession` / `PortfolioSession` / `QuickSession` 逐层转发 pause/resume；暂停时**保留 current（含 frontier）与已完成的 cell 结果**，节点计数不重复累加（`nodes() = nodesDone + current.nodes()`）。
  - Gameplay 新增 `parked / parkedDigest / parkedPlayer`：暂停时把 job 停在这里；再点「计算」若 **stable digest 相同 + 同一 player 对象 + 仍在战斗** 就 `resume(quickBudget())`，否则释放现场重开。`parkedPlayer` 用来挡 SL（读档会换 `AbstractDungeon.player`）。
  - 缓存：只有 converged 结果才 `PlanCache.put`；暂停快照不写缓存（所以第二次点击不会变成「缓存命中」）。**例外见 P8-7**：快照的线已打到战斗结束（`Result.lineFinished`）时写入缓存，但只显示一次。
- **代价**：暂停期间常驻一份搜索现场（frontier + 每 Node 一份克隆世界），量级等于那次搜索的峰值；只保留一份，遇到局面变化/换玩家/战斗结束/新答案就释放。resume 时多做一次 `rungDeadlines` 数组加法（≤4 项）。
- **风险**：①`extra` 重复叠加或 `startedAt` 没还回去 ⇒ 续算一开就超时；`resume()` 幂等（非 paused 直接 false）。②暂停快照与「算完」共用 `Result`，靠 `pausedSnapshot` 区分，面板文案必须读它。③SL 后续算不可能（对象换新），已由用户接受。
- **对 mod 的影响**：面板状态行（见下）；自动出牌按暂停快照照常能走（和以前「停止时采用当前最优线」一致）；搜索结果只多不少；Deep（Shift+F8）停止时也走 snapshot 收尾，不再空转。
- **验收**：①战斗中点「计算」→ 再点「计算」= 停 → 面板显示「未算完，已保留现场」；②同局面再点「计算」→ 状态「继续计算中…（第 N 轮，本轮 +Ns）」，日志 `quick search: RESUMED`；③出牌后再点 → 正常重新搜索；④SL 后点「计算」→ 不显示上局计划、直接重算。

## P8-2 药水逐瓶（智能 / 强制 / 禁用）

- **目的**：像 STS2 的 `SolverPotionDirective` 一样逐瓶设置；强制 = 这条世界线必须喝到它。
- **原来怎样**：只有整条腰带的 `search.potions=allow|ban` 一个开关（面板「药水: 允许/禁用」）。
- **改后怎样**：
  - 新增 `search/PotionPolicy.java`：`Mode{SMART,FORCE,DISABLED}`；`modeFor(slot,id)` 读 settings `potions.directive.<slot>=<potionId>:<MODE>`；**id 不符即视为过期指令并忽略**（槽位不是药水本身）；`allowsUse(slot,id)`、`mustUse()`、`satisfied(set,path)`、`cacheTag()`、`summaryLabel()`、`cycle(slot,id)`。
  - `Limits`：`potionDirective(slot)` / `setPotionDirective` / `setPotionsBanned`；`potionsLabel()` 改为三态摘要（智能 / 强制 N 瓶 / 逐瓶 / 禁用）。
  - `Legal.actions()` 逐槽判 `allowsUse`（DISABLED 不枚举，整带 ban 仍优先）。
  - `Solver.Session` 构造时读一次 `mustUse`；候选接受处（best 两条更新 + `provenOptimal`）要求线路满足强制；`finish` 再校验一次写入 `Result.forcedUnsatisfied`。
  - `PlanCache.key` 三处调用点都拼 `PotionPolicy.cacheTag()` ⇒ 改策略必换键；缓存命中若 `forcedUnsatisfied` 直接作废。
  - Gameplay：`forcedUnsatisfied` ⇒ 不采纳计划、不写缓存、状态行「按当前强制药水设置无解：搜到的线没有喝 [ids]」（quick 与 deep 两条路径都判）。
  - 面板：`PanelLayout.potionMenuRect / potionMenuHit / potionRowHeight`（弹层在面板左侧，10 键网格不动）；`Panel` 新增 `potionMenuOpen / potionMenuHover`，药水按钮开合弹层，逐行「槽N 名称: 状态」，第 0 行是整带允许/禁用；弹层先于网格命中，点击空白关闭；弹层在 `drawPlanText` 之后绘制（路线条不能盖住它）。
- **代价**：每节点一次 `satisfied()` 调用（强制集为空时立即返回，零分配）；每次搜索读一次腰带；弹层每帧最多 5 行文字。
- **风险**：①强制线可能被 beam 剪掉 ⇒ 报「无解」而非悄悄降级（按用户要求，宁可说无解）；②指令绑 id，换药水后旧指令失效（有日志）；③强制集按「当前腰带」算，同 id 第二瓶算已满足（语义边界）。
- **验收**：①点「药水」→ 弹层出现，点某行循环 智能→强制→禁用；②按钮标签随之变化（「药水: 强制 1 瓶」）；③禁用某瓶后计划里不再喝它；④强制某瓶后计划必喝；喝不到时状态行报「无解」。

## P8-3 结束回合闸门

- **目的**：长线战斗（腐化+死枝 打心脏，5 回合后）自动出牌不再卡在「结束回合」。
- **原来怎样**：`decideEndTurnRisk` 在自动模式下 `hpAfter <= max(5,maxHp/10)` 返回 STOP；`risk==null||!risk.ok` 也 STOP。STOP ⇒ `stopAutopilot` 且**这一步不执行** ⇒ 观感就是卡在结束回合。
- **改后怎样**：自动模式永不 STOP（未知风险/低血/致死都返回 WARN 或 ALLOW）；手动模式的致死仍保留「再点一次强制执行」的二次确认。预测结果写入 `riskNote`，在面板状态区显示一行「⚠ 结束回合风险：…」，日志仍打 `end-turn risk: … -> WARN`。另在结束回合等待处加**只记日志**的诊断：闩锁未消费时每 4s 打 `endturn-latch`（queued/ending/singleTarget/relicView/screen/turn/settled），用来区分「闩锁没被消费」与「这一拍慢」。
- **代价**：零（一次判定 + 一次布尔读）。
- **风险**：自动模式可能在低血回合继续推进（用户明确要求「闸口删掉」）；真正的致死只提示不拦，可能真的死——面板与日志都有记录。
- **验收**：①长线战斗自动出牌不再停在第 5 回合的结束回合；②`solver.log` 若仍卡，搜 `endturn-latch` 一行即可定位是哪个状态没清；③手动点结束回合遇致死时仍要按两次。

## P8-4 缓存释放与停放 TTL（user m00796 追加）

- **目的**：确认缓存不会无界增长拖慢游戏；并让「局面变了」的旧答案自动让位。
- **原来怎样**：`PlanCache` 是 64 条 FIFO（`MAX_ENTRIES=64`），`put/get` 只校验 plan 非空；旧局面的计划会一直占坑，直到被挤出。停放现场（P8-1）没有时间上限，只要不点「计算」就一直持有整棵搜索树。
- **改后怎样**：
  - `PlanCache.retain(stateDigest)`：只保留 key 里含当前 `Digest.stable()` 的条目，删其余并记 `plan cache (m00448): dropped N entries of other positions, kept=M`。
  - `Gameplay.startQuickSolve` 在拼 `cacheKey` 之前比较 `lastSolveDigest`：不同 ⇒ `retain(digest)`，再刷新 `lastSolveDigest`。**SL 恢复同一局面 ⇒ digest 相同 ⇒ 条目保留**（用户 m00796「sl 不算」）。
  - `Limits.parkTtlMs()`（settings `search.parkTtlSeconds`，默认 600s，≤0 关闭）→ `Gameplay.maintainParked()` 在 `boardStamp()` 变化（turn/HP/block/hand.size/potions.size）或超时后 `releaseParked`。
  - 面板自带缓存（`wrapCache` >32/>64、`widthCache` >4000）已核对为有界，无需改。
- **代价**：每次点「计算」一次 `Digest.stable` 字符串比较（微秒级）；`retain` 遍历 ≤64 条 key 做子串匹配（仅局面变化时）。内存反而下降。
- **风险**：①`retain` 的匹配串是 `"|"+digest+"|"`，若将来 `key()` 格式改动必须同步；②误删只影响「同局面重算速度」，不会给错答案；③停放 TTL 到点后现场释放，再点「计算」是重新搜索（日志 `released parked search (idle timeout)`）。
- **对 mod 的影响**：搜索结果不变；面板与日志多两类行；自动出牌不受影响。
- **验收**：①A 局面算完 → 出牌进入 B → 点「计算」，日志出现 `dropped N entries`；②A 局面算完 → 直接点「计算」→ 仍「缓存命中（未重新搜索）」；③SL 回同一局面 → 仍命中（不重算）。

## P8-5 停止后再点「计算」= 重新开始（B221，user m00869）

- **目的**：让「停止 → 再点计算」在同一局面下真正续算，而不是从零重搜。
- **原来怎样**：B220-1 的续算分支已经存在，但 `startQuickSolve` 在 `canResumeParked(digest)` 之前就调用了 `StaticCalibrate.beforeSearch()`。校准对每个候选字段执行 register→unregister，`dynamicGeneration` 每候选 +2（日志里 58 → 66），而镜像网表**一个字段都没变**。`World.install` 原先只比 `staticsGeneration`，于是停放树在 resume 第一帧抛 `IllegalStateException: this world was captured before a run-time static registration (58 -> 66)`；`Gameplay` 捕获后 `releaseParked`，再点只能全新搜索——表现就是「停止后再点=重新开始」。
- **改后怎样**：
  - `Gameplay.startQuickSolve`：校准挪到续算/释放分支**之后**，只对新搜索执行；`Digest.ofCurrent()` 提前到分支之前（续算判据需要它）。
  - `Statics.layoutIdOf(Spec[])`：按数组身份缓存的 FNV-1a 指纹，覆盖 `kind.ordinal()`、`label()`、`owner.getName().hashCode()` 与数组长度；数组只在注册变化时重建，常规路径零开销。
  - `World` 捕获时记 `staticsLayout`；`install()` 仅在**布局指纹不同**时抛异常，纯计数器抖动放行并打 `Log.warnEvery("statics-churn", 30s, …)`。
- **代价**：每次 `install` 多一次 `int` 比较；仅计数器变化时多一次指纹计算（数组身份缓存命中即常数）。
- **风险**：①布局指纹用 `label()+owner 名` 而非 `Field` 身份，同名同类字段理论上可碰撞（实际一数组内不会重名）；②真正的注册（新字段/改序）仍抛异常，与 B109 一致；③若暂停期间确有新字段注册，续算依旧会失败并释放现场，退化为重新搜索（不会给错答案）。
- **对 mod 的影响**：面板出现「继续计算中…（第 N 轮，本轮 +Ns）」；日志 `RESUMED` 后不再跟 `ERROR quick search failed`；搜索口径不变。
- **验收**：同局面停止 → 再点「计算」→ 状态「继续计算中」，solver.log 依次 `PAUSED` / `RESUMED` 且无 `quick search failed`；换局面再点 → 仍走新搜索。

## P8-6 药水策略没有真正参与搜索（B222，user m01003）

- **目的**：让「改药水策略」既影响下一次搜索，也影响屏幕上已有的答案，并且 FORCE 不再被 tier 合并/提前收工吞掉。
- **原来怎样**：
  - 点击后先走续算：`canResumeParked` 只比 `parked` 是否为空、是否算完、是否在战斗、是否同一 `player`、`stable digest` 是否相同。策略不在 digest 里（它不是局面），所以改完策略再点「计算」直接**续算旧树**——那棵树构造时抓的 `mustUse` 还是旧策略。更糟的是续算分支用**当前**策略重建 `quickCacheKey`，`finishQuick` 会把旧策略的答案存进新策略的键，之后命中缓存拿到的是违规线。
  - `PotionTieredSession.merge()/better()` 只按 net 择优：tier 0（不喝药）必然 net 最好但不可能满足 FORCE，于是它占住 `best`，最终报「按当前强制药水设置无解」，即使 tier 1 有合规线。`tierDone`/`cellDone` 的提前收工 `r.win && (r.provenOptimal || netOf(r) <= 0)` 也可能在违规线上收工。
- **改后怎样**：
  - `Gameplay.parkedPolicy`：停放时记 `PotionPolicy.cacheTag()`，`canResumeParked` 要求二者相等；`releaseParked` 清空。
  - `Gameplay.afterPotionPolicyChange()`：改策略即 `releaseParked`，并且若 `quick != null` 则 `quickRestartRequested = true; stopQuickSolve();`（复用「第二次按计算」的重启机制），运行中的搜索按新策略重来。
  - `PotionTieredSession.better()` 先比 `forcedUnsatisfied`；`tierDone`/`cellDone` 的提前收工加 `&& !r.forcedUnsatisfied`。
- **代价**：每次读面板标签/建缓存键都算一次 `cacheTag()`（≤9 槽字符串拼接，微秒级）；`better()` 多一次布尔比较。改策略会丢掉已暂停的树并重开搜索（这是正确性要求的代价）。
- **风险**：①策略不进 `Digest`（它不是局面），设计上靠 `parkedPolicy` + 缓存键两道兜底；②deep 搜索（`startDeepSolve`）不受 `afterPotionPolicyChange` 影响，改策略时它仍按旧 `mustUse` 跑完——结果按旧策略键落缓存，不会污染新键；③FORCE 下 tier 0 仍先跑（40% 预算）后才轮到 tier 1，纯浪费；④强制瓶数 > `tierCount` 上限时任何 tier 都不合规，会如实报无解。
- **对 mod 的影响**：改完策略立即作废旧答案（面板回到无计划，再点才是新搜索）；FORCE 的搜索结果可能从「无解」变成一条合规线；其余搜索口径不变。
- **验收**：①设一瓶 FORCE → 再点「计算」→ 日志应出现 `quick search` 新开（无 `RESUMED` 或 `RESUMED` 前先 `released`），面板不再是旧线；②FORCE 一瓶且该瓶可喝 → 结果计划里出现该瓶，不再报「无解」；③改回 SMART → 再点，缓存键变化，不复用强制答案。

## P8-7 SL 后拿回 SL 前的快照答案（B223，user m01156/m01260）

- **目的**：用户的设计是「SL 之后第一次点「计算」给出 SL 前算完的最优路线（缓存），下一次点才重算」。原实现完全不满足：SL 后既不能续算（停放树绑 `player` 对象，读档即释放），也没有缓存可拿（暂停快照从不入缓存），于是每次都从零重搜。
- **原来怎样**：`finishQuick` 的唯一写入点是 `if (key != null && !wasPaused) PlanCache.put(key, r);` —— 凡是暂停（stop/time/nodes）都不写。而用户所有 10 次结束都是 `wasPaused=true`，`solver.log` 里 `plan cache` 命中/写入行 **0 条**。另一半问题：缓存命中没有「只给一次」的概念，一旦写入，同局面每点都命中，除非先出牌改 digest —— 这正是问题 1 的复现路径。
- **改后怎样**：
  - 缓存条件放宽为「算完，**或** 快照的线已打到战斗结束」：`boolean snapshotAnswer = wasPaused && (r.lineFinished || r.win);`，`if (key != null && (!wasPaused || snapshotAnswer))` 才 `put`；暂停快照额外置 `r.pausedSnapshot = true`（收敛答案置 false）。依据 `Solver.Result.lineFinished` 的语义：「the returned line was walked to the end of the battle (win or death)」——即用户 m00518 说的「世界线打完了」。
  - 一次性显示：新增 `Gameplay.cacheShownKey`。命中一条 `pausedSnapshot` 缓存时显示「缓存命中（SL 前的快照答案，未重新搜索）· 再点「计算」重新搜索」并记住 key；同一 key 的下一次点击先用 `PlanCache.peek` 确认它仍是快照答案，再 `PlanCache.remove` 消费掉并开始新搜索（日志 `plan cache (B223): … consumed it and searching again`）。若该 key 在这期间已被一条**收敛**答案覆盖（`pausedSnapshot=false`），则不消费、照常命中。
  - 诊断：每次点击打 `plan cache (B223): lookup digest=<hex> boardMoved=<bool> entries=<n> shownOnce=<bool> accepted=<bool>`，用于下次 SL 实测时判断 digest 是否真的变。
- **代价**：缓存最多多一条（仍受 64 条 FIFO 约束）；每次点「计算」多一次 `size()` 与一行日志（日志走 `Log.info`，非节点循环）；`peek/remove` 是 O(1) `LinkedHashMap` 操作。
- **风险**：①缓存键是「按下停止那一刻」的完整局面，只有 SL 回到**完全相同**的局面才命中（先出一张牌再停，SL 回到回合起点 → 手牌/能量不同 → 不命中，属合理）；②`lineFinished` 的语义含「线走到死亡」，因此以死亡收尾的快照也会被缓存一次——面板照实显示负收益，与「算完=赢」不是同一回事；③消费条目只影响重算速度，不会给错答案；④`retain`（P8-4）在局面变化时仍会删掉它，行为不变。
- **对 mod 的影响**：面板多一种命中文案与一种快照收尾文案；SL 后第一次点「计算」立即出线（不耗预算），第二次起才搜索；自动出牌按这条缓存线照常执行；搜索口径不变。
- **验收**：①同一局面算到暂停（`lineFinished=true` 或有 win）→ SL 回同一局面 → 点「计算」→ 面板「缓存命中（SL 前的快照答案…）」，日志 `plan cache: hit` 与 `plan cache (B223): stored a snapshot whose line ends the fight`；②再点「计算」→ 日志 `consumed it and searching again`，进入新搜索；③暂停时线没打完 → 不缓存，SL 后直接重搜（状态无「缓存命中」）；④把秒数切到 60s/120s/300s/600s 各跑一次，预算行显示的秒数与挡位一致（0=不限）。

## 回滚

| 改动 | 回滚方式 |
| --- | --- |
| 停/续 | `converged()` 改回恒 true（每次都收尾）；或删 `canResumeParked` 分支 |
| 停后续算 B221 | 把校准移回 `canResumeParked` 之前，并让 `World.install` 改回只比 `staticsGeneration`（旧行为） |
| 药水逐瓶 | 删 `potions.directive.*` 行（全部回到 SMART）；`search.potions=ban` 仍是整带禁用 |
| 药水策略参与搜索 B222 | 删 `parkedPolicy` 判据与 `afterPotionPolicyChange` 调用；`better()` 去掉 `forcedUnsatisfied` 比较，`tierDone/cellDone` 去掉该条件（即回到 B220 行为） |
| 结束回合闸门 | `decideEndTurnRisk` 恢复 STOP 分支；闩锁诊断只是日志，可整段删除 |
| SL 快照答案 B223 | `finishQuick` 的缓存条件改回 `!wasPaused`；删 `cacheShownKey` 与 `PlanCache.peek/remove` 调用（方法本身留着无害） |
