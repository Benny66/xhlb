## MODIFIED Requirements

### Requirement: 进度必须真的能到 100%

界面显示的百分比 MUST 与完成判定使用同一个口径，且 **100% 必须是真的可达**——玩家正常削（把能划到的地方都划过、并换方向补齐）就必须能削到 100%，不得出现「最多只能到 90% 几，永远差一口气」的情况。

**现状（本变更后）**：完成阈值 `COVERAGE_COMPLETE = 1.0`。旧口径是 0.92，当时真机实测只能到约 0.90，两者不匹配；现在可达性已被两路独立验证坐实——单测 `PeelReachabilityTest` 走真实链路量出「竖划 5 刀/遍第 18 遍到 100%、横划 6 行/遍第 17 遍到 100%、理想稠密协议第 1 遍即 100%」，真机 `344e9023` 按 `tools/peel-100pct-device.sh` 的协议（竖划 + 斜划 80 刀到 99.9x%，再补横划）约 **110–150 刀**到精确 100%，同帧 `percent=100` 与 `advance=auto`。`MUST NOT` 再靠「把阈值调回 0.96/0.92」或「把显示口径做归一化」来伪造 100%。

**显示口径（`PeelHud.progressPercent`）**：

```
byArea   = coverage / COVERAGE_COMPLETE           // COVERAGE_COMPLETE = 1.0
bySector = worstSector / SECTOR_MIN_COVERAGE      // SECTOR_MIN_COVERAGE = 0.90，仅用于显示兜底
percent  = if (byArea >= 1 && bySector >= 1) 100 else min(99, round(byArea * 100))
```

**为什么未完成时必须封顶 99**：阈值是 1.0 时，`round(coverage × 100)` 在 `coverage ≥ 0.995` 就会算出 100，而那时一个 texel 都还没削完——会出现「显示 100% 但不换根」的错位。封顶 99 保证「100」这个词与「已判定完成、正在换根」严格同帧。

#### Scenario: 正常削能到 100%

- **WHEN** 玩家在胡萝卜正反两面来回划动，把每一处能划到的地方都划过（期间胡萝卜自转），必要时换方向补齐最后几百个 texel
- **THEN** 显示百分比能一路涨到 100%，并立刻换根
- **AND** 不依赖任何超常操作（例如不需要刻意去划最顶端和最末端的极点）

#### Scenario: 百分比单调且与完成一致

- **WHEN** 玩家持续削同一根，`coverage` 从 0 涨到 1.0
- **THEN** 百分比单调不减；`coverage = 0.999` 时显示 `99%` 且不换根，`coverage = 1.0` 时显示 `100%` 并在同一帧换根
- **AND** 换根后立刻回到 0%

#### Scenario: 半途不虚报

- **WHEN** 覆盖率实际为 0.40（或 0.995 这种「差几百个 texel」的状态）
- **THEN** 显示 40%（或 99%），不得因为四舍五入或归一化而提前显示 100%
