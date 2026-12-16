# 来源与升级说明（第三方技能，勿在此目录内改上游文件）

本目录是 **nextlevelbuilder/ui-ux-pro-max-skill 的原样快照**，上游文件逐字节未改动
（拷后用 SHA-256 对上游比对过 SKILL.md 与 data/styles.csv，两者一致）。
本项目与上游的差异统一写在同目录的 `PROJECT.md`，摘要写在 `SUMMARY.md`。

| 项 | 值 |
|---|---|
| 上游仓库 | https://github.com/nextlevelbuilder/ui-ux-pro-max-skill |
| 上游路径 | `.claude/skills/ui-ux-pro-max/`（技能本体；仓库根的 cli/、templates/、docs/ 是开发分发设施，不在本目录） |
| 拉取 commit | `95b29e8302d486bb41278b3e0d3602637d7e059a`（2026-12-10） |
| 拉取日期 | 2026-12-11 |
| 许可证 | MIT（仓库根 LICENSE 已拷入本目录） |
| 包含文件 | `SKILL.md`、`data/**`（含 `data/stacks/vue.csv`）、`references/pro-rules.md`、`references/quick-reference.md`、`scripts/*.py`（search / core / design_system / preview / reasoning_contract / validate_data）、`LICENSE` |

## 省略了什么

- `scripts/tests/**`：上游自带测试套件（约 40 个文件），SKILL.md 的工作流不引用，
  为它保留的运行价值为零，故省略；需要回归验证数据完整性时用保留下来的
  `scripts/validate_data.py` 即可，或升级时从上游临时拉取。
- 仓库根的多语言 README、`skill.json`、`.releaserc.json` 等：分发/发布配置，不是技能本体。

## 如何升级

```bash
# 1. 拉最新代码到临时目录（别直接往项目里 clone）
git clone --depth 1 https://github.com/nextlevelbuilder/ui-ux-pro-max-skill /tmp/uiux

# 2. 看新 commit，与上表比对有无变化
git -C /tmp/uiux log -1 --format=%H

# 3. 按「包含文件」清单重新整包拷贝（保持省略清单不变），更新上表 commit 与日期

# 4. 重新生成各工具壳并校验
node tools/sync-skills.mjs
node tools/sync-skills.mjs --check

# 5. 冒烟测检索脚本（纯标准库，Python 3 即可；--domain 与 --stack 不能同传，分两次查）
python dev-skills/vendor/ui-ux-pro-max/scripts/search.py "dashboard" --domain style
python dev-skills/vendor/ui-ux-pro-max/scripts/search.py "dashboard" --stack vue
```

## 已知适用边界

- 检索脚本需 Python 3（标准库实现，零第三方依赖；本机实测 3.10 可用）。
- 上游数据是全球化口径（配色/字体/风格库），本项目的落地口径见 `PROJECT.md`：
  上游只作选型参考，颜色/字体/间距一律映射到 `--dcdr-*` 令牌。
