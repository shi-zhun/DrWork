# specs —— 需求与验收用例（AI 交付链路产物）

默认交付流程：`dev-skills/requirement-delivery.md`（需求对接 → 验收用例 → 实现 → 自动执行 → 报告）。

用户只在**需求对接**阶段参与；之后的用例生成、实现、造数、真实浏览器验收、修复回环均由 AI 完成。

> SDD 是可选方法：复杂/架构/公共契约/数据模型变更时，可按 `dev-skills/spec-driven-development.md` 另写 `SPEC-*.md` / `plan*.md` / `tasks*.md` / `validation*.md`；普通需求不强制写 SPEC。
> 历史 `specs/<id>/` 中的 SDD 产物保留不动；新需求默认使用 `REQ.md` + `TEST-CASES.md`（确有技术规格深度需要时再追加 SDD 文档）。

## 目录约定

```
specs/
  _template/
    REQ.md             需求文档模板（需求对接阶段产物）
    TEST-CASES.md      验收用例矩阵模板（由 REQ 生成，禁止从实现倒推）
  <req-id>/
    REQ.md             已确认的需求（status: confirmed）
    TEST-CASES.md      验收用例矩阵（每条 AC 至少 1 条 P0 用例）
    SPEC.md            （可选）需要 SDD 技术规格时才写：契约/数据模型/边界/步骤/验证
```

运行期产物（不提交）：

```
tests/seeds/<req-id>.mjs                     可重跑种子脚本
output/playwright/<req-id>/REPORT.md         验收报告 + 逐条证据
output/playwright/<req-id>/*.png             真实浏览器截图
```

## <req-id> 命名

小写 kebab-case，简短且稳定，例如 `workspace-search-filter`、`subagent-parallel`。同一需求的追加变更在 `REQ.md` 末尾记版本变更，用例矩阵同步追加，不新建目录。

## 流程速查

1. **需求对接（用户确认）**：写 `REQ.md` → 用户确认 → `status: confirmed`；
2. **生成用例**：只读 REQ + 接口/页面契约，写 `TEST-CASES.md` 并冻结；
3. **实现**：按编码手册实现 + 规则单测（复杂/契约类改动可选按 SDD 补技术规格，普通需求不强制）；
4. **自动验收**：种子 → API 断言 → Playwright 真实浏览器逐条执行；
5. **交付**：`output/playwright/<req-id>/REPORT.md`（AC → TC → 结果 → 证据）+ 修复轮次记录。
