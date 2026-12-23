# Capability Map: DrWork Skills V1（全新重构）

> Phase 0 产出。2026-12-22 批准。
>
> 性质：**全新重构**，不是新建并存。旧 `skill_definitions` / `SkillCatalogProvider` /
> `SkillLoadTool` 就地替换，旧数据全部删除、不迁移、不兼容。
> 命名：项目/产品统一称 **DrWork**，不再用 dcdr/DrWrokL（仅称呼约定，不代表改代码包名/仓库路径）。

## 模块表

| Module id | 职责 | Depends on |
|---|---|---|
| `skill-core` | 新技能定义：SKILL.md 格式（frontmatter + 正文 + references/assets 文本 + scripts 任意后缀）、**三级目录发现（内置只读 + 工作区 + 用户级）+ 扫描/短 TTL 缓存**、整包 ZIP 导入导出、校验与唯一性；删除旧 `skill_definitions` 表与实体 | — |
| `skill-state` | 四态模型（`on`/`name-only`/`user-invocable-only`/`off`）+ override 优先级合并 + 可见性解析 | `skill-core` |
| `skill-catalog` | 渐进披露：目录 PromptFragment（metadata 常驻）+ 按需加载工具；替换旧 `SkillCatalogProvider`/`SkillLoadTool` | `skill-core`, `skill-state` |
| `skill-expert-binding` | `AgentDefinition.skillNames`；技能目录按当前专家收敛 | `skill-catalog` |
| `skill-versioning` | 技能版本快照 + diff，仿 `agent_definition_versions` | `skill-core` |
| `skill-marketplace` | SkillHub 远程清单 + 在线安装 + 导入导出（含防覆盖标记） | `skill-core`, `skill-versioning` |

## 构建顺序

```
skill-core → skill-state → skill-catalog → skill-expert-binding
skill-core → skill-versioning → skill-marketplace
```

## 全局边界（所有模块共同遵守）

- 技能目录包 = SKILL.md + 参考资源 + 可选的 `scripts/`（后缀不限，按 `script-interpreters` 解释）；**脚本必须 OS 隔离执行**：绑定空间时在挂载空间根的隔离容器执行（空间授权/执行开关/审批门/审计），未绑定空间时走 opensandbox 一次性容器（禁网/非 root/配额/超时/并发闸/CodeGuard/审计）；容器不可用直接失败，绝不在宿主直接执行。
- 存储：**文件为运行时真相**（三级目录：内置 `<app>/skills-builtin/` + 工作区 `<workspace>/.drworkl/skills/` + 用户 `~/.drworkl/skills/`，同名用户级 > 工作区级 > 内置级）；扫描 + 短 TTL 缓存 + mtime 失效 + `forceReload` 显式刷新。DB 不存技能正文。
- 技能包对外导入/导出为**整包 ZIP**（SKILL.md + references/assets/scripts + 附属文件），解压校验路径穿越/条目数/体积；市场引入的技能**落盘成 SKILL.md + 资源文件**，与本地技能同构；来源元数据写进 frontmatter（可选 sidecar），不建第二套 DB 真相。
- 来源借鉴 WorkBuddy 5.13.2（`@genie/agent-harness`）的 SKILL.md 格式、三级目录、三级渐进披露、整包安装与 scripts/ 目录；脚本执行走本项目的 OS 容器隔离，**不引入**其 marketplace 安全审查模型。
- 单实例自部署前提不变，不做多实例锁/租约。
- 越权与不存在统一 404；工作区级技能归属由所在工作区决定，用户级技能归属由操作系统用户目录隔离（沿用 `WorkspacePathResolver` 做路径白名单）。

## 文件落点

- `specs/skills-refactor/SPEC-skill-core.md`（本轮第一份）
- 后续按模块 id 追加：`SPEC-skill-state.md`、`SPEC-skill-catalog.md`、`SPEC-skill-expert-binding.md`、`SPEC-skill-versioning.md`、`SPEC-skill-marketplace.md`

---

**批准记录**：用户于 2026-12-22 确认模块边界、依赖方向与构建顺序（经修订：去掉 `skill-migration`、旧数据全删）；同日确认存储改为两级目录 file-based（工作区 + 用户级）、扫描 + 短 TTL 缓存、市场技能落盘成 SKILL.md。
