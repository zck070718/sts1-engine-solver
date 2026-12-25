# 共享对象自动审计研究原型（不进 mod 构建）

状态：2026-12-25 按用户决定暂停，只留在项目里供以后判断能不能做。这里不在 `src/main/java`，所以 `tools\build.ps1` 不会编译、`mod\sts1-engine-solver.jar` 也不会收录。计划见 `docs/PLAN-SHARE-AUDIT.md`。

## 内容

- `src/main/java/sts1solver/audit/ObjectSnapshot.java`：对象图快照与叶子差分。
- `src/main/java/sts1solver/audit/ReadSites.java`：javassist 静态读写点扫描（表现读分类是方法名启发式，可能错）。
- `src/main/java/sts1solver/audit/ShareAudit.java`：三值裁决。
- `src/main/java/sts1solver/probe/ShareAuditGate.java`：S260 的 9 个用例（含故意暴露误判的 NameTrap）。
- `src/main/java/sts1solver/probe/ShareAuditProbe.java`：S258/S259 窄原型。
- `PROBE-INTEGRATION.patch`：原 `Probe.java` 的注册和 `check` 可见性改动，针对 d7fb948 的源码；Probe 以后改过时按上下文手工合。
- `evidence/S260-share-audit-candidates.json`：最后一次 S260 报告副本。

## 恢复研究（不是在发布 mod）

在项目根目录执行：

```powershell
Copy-Item research\share-audit\src\main\java\sts1solver\audit -Destination src\main\java\sts1solver\ -Recurse
Copy-Item research\share-audit\src\main\java\sts1solver\probe\ShareAudit*.java -Destination src\main\java\sts1solver\probe\
git apply research\share-audit\PROBE-INTEGRATION.patch
powershell -NoProfile -ExecutionPolicy Bypass -File tools\build.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File tools\install.ps1 -SkipBuild
powershell -NoProfile -ExecutionPolicy Bypass -File tools\run.ps1 -Gates S258,S259,S260
```

跑完把复制回去的 5 个文件删掉 / 还原 `Probe.java` 再重新构建安装，避免带实验类的 jar 留在 mods 目录。S260 输出在 `C:\Users\YOKI\sts1-engine-solver\share-audit-candidates.json`。

## 不能忘记的限制

- 最后自测：32 PASS / 0 FAIL，9 outcomes；`CANDIDATE_WHITELIST` 仅是候选，不是自动通行证。
- `NameTrap.update()` 读 `gameState` 被判成 CANDIDATE，证明当前按方法名的表现读分类会误放行，修好前不能接入求解。
- 尚未做逐字段写拦截/调用栈；快照在预算截断、同值写入等情形只能给 INCONCLUSIVE。
- 单字段静态扫描平均约 223 ms，逐字段扫当前 835 个克隆字段估计 186 s；一次 jar 单遍索引约 0.55 s，但是另一个尚未接入证明链的基准程序。
