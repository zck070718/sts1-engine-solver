# PLAN-SHARE-AUDIT — 共享对象自动审计（2026-12-25：只留项目，不进 mod）

> 来源：用户 m01536 要求把四层自动审计做完整、用极端例子测正确性与成本；用户 m02025 决定「写进计划，自动审计器不要放到 mod 文件里面，就留在项目地址里看之后能不能做到」。
> 状态：**研究原型，暂停；不是 mod 功能，不接入求解器**。源文件归档在 `research/share-audit/`，不参与 `tools\build.ps1`（它只编译 `src\main\java`）。现行 1.0.26 的构建/安装 jar 中 `sts1solver/audit/`、`ShareAudit*` 类为 0 条。
> 关联：`docs/PLAN-ISOLATION.md`（隔离历史：B168 红闪类展示事件、B213 CharStat、B232–B235 药水红闪与 UndoButtonMod 门控）；`docs/SANDBOX-MECHANISMS.md`。

## 0. 要解决的问题（不是「按卡牌/动画分类」）

沙盒的 `Cloner` 对每个字段只能是「复制」或「共享」。共享对象若只是动画/显示状态，复制它白花钱；但如果它同时被玩法代码读写，共享就会在某条世界线写出另一条线的结果。
因此要判定的是**字段的所有权与读写影响**，不能按类名、卡牌类型或「看起来是动画」判定：`CardGlowBorder.duration` 必须克隆，而同实例的 `scale` 可以是候选；`TopPanel.flashRedTimer` 是候选，但这不能推出整个 TopPanel 都可共享。

目标产出是**带证据的候选白名单**（某类、某字段、某版本、某代理由），不是「自动删除 ClonePolicy 的规则」，也不是在求解时猜。没有证据就继续克隆。

## 1. 原型、位置与恢复方法

- 原型：`research/share-audit/src/main/java/sts1solver/audit/{ObjectSnapshot,ReadSites,ShareAudit}.java`，以及 `.../probe/{ShareAuditGate,ShareAuditProbe}.java`。
- 接入补丁：`research/share-audit/PROBE-INTEGRATION.patch`（在原 Probe 注册 S258/S259/S260，并把 `Probe.check` 改成 package-private）。
- 最近一次报告：`research/share-audit/evidence/S260-share-audit-candidates.json`。说明：`research/share-audit/README.md`。
- 恢复：把两个包复制回 `src/main/java/sts1solver/`，`git apply research/share-audit/PROBE-INTEGRATION.patch`，构建/安装后跑 `tools\run.ps1 -Gates S258,S259,S260`。跑完再撤出；这只用于研究，不是发布步骤。

## 2. 四层原型实际做了什么

1. **对象图快照差分**：`ObjectSnapshot` 从候选对象出发，按深度/对象预算抓取字段；动作前后比较，只报发生变化的叶子路径（比如 `TopPanel.flashRedTimer: 0.0 -> 1.0`）。**尚未做** PUTFIELD/PUTSTATIC/数组/容器级写跟踪，也没有调用栈；预算截断就不可信。
2. **反事实 fork**：给两个分支装同一候选对象；A 分支执行动作，B 分支不执行；比较 `Digest` 以及 `AbstractDungeon` 各静态 `Random` 的 counter/seed。只看 Digest 会漏掉随机数内部状态已变，`randomCounterHidden` 用例就是反例。
3. **静态读点**：`ReadSites` 用 javassist 扫 desktop jar 的 7037 个类（本次 0 跳过）中对目标字段的读/写点，再用**方法名启发式**（render/draw/update/…）给「表现读」分类。**这只是启发式，不是正确性证明**。
4. **三值裁决**：`ShareAudit.decide` 当前规则是：Digest 或 RNG 变化 → `MUST_CLONE`；没有可观察变化 → `INCONCLUSIVE`；快照截断/无读点/扫描不完整 → `INCONCLUSIVE`；只要有一处读点不在表现方法里 → `MUST_CLONE`；否则 `CANDIDATE_WHITELIST`。

**「候选」不等于安全，更不等于自动加入白名单。** 现在只证明能抓出若干真问题、能排除若干假省法，尚不能交给求解器自动放行。

## 3. S258–S260 原型结果（2026-12-25，真游戏自测）

S260 最后跑出 **32 PASS / 0 FAIL，9 个 outcomes**。其中：

| 用例 | 观察 | 裁决 |
|---|---|---|
| `redFlash`（TopPanel.flashRedTimer） | 0→1；读点只在 updatePotions/renderPotions；Digest/RNG 不变 | CANDIDATE_WHITELIST |
| `glowAnimationScale`（CardGlowBorder.scale） | 0→0.159168；只有 render 读；Digest/RNG 不变 | CANDIDATE_WHITELIST |
| `glowBorderDuration`（继承自 AbstractGameEffect.duration） | 1.2→0.24；同一字段共 1258 个读点，读点并非全是表现 | MUST_CLONE |
| `bombFuseDelayed`（TheBombPower.amount） | 3→2，下一回合再变化；Digest 已变 | MUST_CLONE |
| `vulnerableAmount`（VulnerablePower.amount） | 3→2，易伤持续回合是玩法状态 | MUST_CLONE |
| `strengthStack`（StrengthPower.amount） | 1→3，层数改变 | MUST_CLONE |
| `randomCounterHidden`（Random.counter/seed） | Digest 不变，但 miscRng counter/seed 变了 | MUST_CLONE |
| `sameValueWrite`（向 flashRedTimer 写同值） | 没有发生叶子变化，快照差分看不出来 | INCONCLUSIVE |
| `largeGraphBudget`（整个 player，depth=2，budget=200） | observedObjects=217，被预算截断 | INCONCLUSIVE |

### 3.1 必须记住的漏洞：按方法名当「表现读」会误放行

自测里的 `NameTrap` 是 `private static final class NameTrap { private int gameState = 7; public int update() { return gameState + 1; } }`。`ReadSites` 扫到唯一读点在 `update`，于是 `allReadsPresentation=true`，`ShareAudit.decide` 返回 **CANDIDATE_WHITELIST**——但 `gameState` 显然是玩法状态。这个错误结果是故意保留的回归用例，不是通过标准。
这说明第 3 层/第 4 层现在只能做研究辅助，**不能据此自动放行**。

## 4. 成本（S260 实测，单状态样本，不是上限）

- 单候选的静态 readScan 在最后报告里为 **206.8–280.0 ms**；更早几轮观察到约 0.2–0.7 s 的波动。
- 字段快照 capture 平均 **2.6–36.1 µs**；before/after/diff 常为亚毫秒级。
- fork 预热第一例 **225.8 ms**（redFlash），其余 warmed 约 **1.5–5.2 ms**；install 约 0.5–15 ms；单个候选从快照、fork 到静态读点大约 **0.4–0.8 s**。
- 前 7 个用例的一次整轮约 **5.08 s**（最后 9 个用例的完整挂钟未单独计时）。
- **只看「这次克隆后实际产生的字段」**：tinyFight 状态 `specs=675, invoked=36, failed=0, cloneMs=1.4`，克隆对象 609 个，distinct declared field slots = **835**（game 806、jdk 15、other 14；来自 `Cloner.identity()` 的非数组对象 + `Reflect.instanceFields` + `!ClonePolicy.shareField`）。
- 对其中 6 个字段做 6 次冷 `ReadSites.scan`：200.2、196.0、230.6、186.3、191.1、332.0 ms，**平均 222.7 ms**；按这个样本线性外推 835 个约 **186.0 s**（不是实测全程，也不是所有游戏状态）。
- 全量 35,612 个 distinct 字段逐个扫会到 **4–7 小时**；离线单遍原型 `StartupScanBench` 冷 JVM 已测 **0.54–0.58 s**：7037 类 / 50,451 方法 / 1,433,694 条指令 / 225,834 个字段引用（读 170,997、写 54,837）/ 35,612 个 distinct 字段（读 31,242、写 32,215）。它还没有分类型层次、数据流或动态证据。

## 5. 之后如果重启：先正确性，后速度

1. **拆掉方法名启发式。** `NameTrap` 必须先变成 MUST_CLONE/INCONCLUSIVE。读点是否影响玩法要靠可核查的调用语义、数据流或人工证据，不接受「方法名像 render」当证明。
2. **补动态证据。** 快照差分看不见同值写入、瞬时写后还原或被预算截断的图；需要写拦截/调用栈/owner 集合（目标对象是 owned 还是 live），覆盖数组、容器、继承字段、反射、内部类、多线程定时器。先按「写入落到谁身上」分类，再看 action 对全状态 Digest 的因果。
3. **白名单要有范围与失效。** 只登记 `(jar/mod 指纹, 类, 字段, 理由, 证据, 日期)`；缓存随 mod/游戏版本失效；任何不确定都回退克隆。不得因「某状态下没观察到写入」就放行。
4. **速度走单遍索引 + 惰性验证。** 目标：比逐字段 186 s 快 100 倍，即 **≤1.86 s**。路线是：克隆后取当前目标字段集（约 1.4 ms）→ 启动一次解析 jar 建 field→read/write site 索引（单遍原型约 0.55 s）→ 按 jar/mod 指纹缓存 → 只对动态观察有写入的字段做 fork/快照 oracle。必要时按 class/jar 分批（例如每批 50–100 ms）。这只是测算出来可行的路线，尚未实现完整索引/证明替换。
5. **测试矩阵。** 现有 9 例之外，还要有：容器/数组共享、别名对象、同值写、瞬时写、延迟引爆（The Bomb）、RNG 隐状态、继承字段、反射写、大图截断、跨 fork 污染、真实 mod 钩子在 sandbox 窗口内写 live 的情况。性能目标只有在正确性不退化时才成立。
6. **发布边界。** 在误放行清零、证据可复核、成本达标前，只做研究原型；不写进 mod 构建、不写进发布 jar、不改 `ClonePolicy`/`Solver` 的默认裁决。

## 6. 当前已做的收尾（2026-12-25）

- `src/main/java/sts1solver/audit/`、`probe/ShareAuditGate.java`、`probe/ShareAuditProbe.java` 已移出 mod 源码树；`Probe.java` 的 S258–S260 注册和 `check` 可见性改动已还原。
- `tools\build.ps1` 重新构建 153 个源文件、582 条目的 clean 1.0.26；已安装。当前安装 jar 的 sha256 为 `E472D724F875A18A945344760EA1DC61E9E21182BFA45CCA1A10669438CACB46`（1379257 B），`sts1solver/audit/` 与 `ShareAudit*` 条目 0 条（已有的 `probe/ActionAudit`、`probe/AuditProbe` 不属于本原型，仍在）。
- 本文件是计划，不是发布说明；以后恢复研究按第 1 节 README 的步骤。
