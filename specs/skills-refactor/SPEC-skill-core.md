# Spec: skill-core — V1

Status: approved（2026-12-22；2026-12-23 按用户拍板修订：整包 ZIP 导入、脚本后缀不限、OS 隔离为硬约束）
Module id: `skill-core`（见 `capability-map.md`）
依赖：无
性质：全新重构的地基；旧 `skill_definitions` / `SkillDefinitionEntity` / 旧 `SkillService` 就地替换，旧数据全删。

> 包路径已核实为 `com.drwork.agent`（仓库已完成包名迁移；AGENTS.md 里的 `com.dcdr` 是过时信息）。
> 全 spec 中的源码路径均按 `com/drwork/agent` 写。

---

## ASSUMPTIONS I'M MAKING

1. **存储 = 文件为运行时真相**（不是 DB）。技能以 SKILL.md 目录包形式存在磁盘，每次使用按扫描结果读取；DB 不存技能正文。推翻上一版的「DB 为运行时真相」假设。
   **创建落点（2026-12-22 用户拍板）**：`POST /api/skills` 默认写到**用户级** `~/.drworkl/skills/` —— 前端技能管理页是全局页面不绑定空间，且与 WorkBuddy「默认装到用户级、除非显式要项目级」一致。工作区级技能由用户直接在 `<workspace>/.drworkl/skills/` 编辑/被扫描发现。
2. **三级目录**：工作区级 `<workspace>/.drworkl/skills/`（随项目共享）+ 用户级 `~/.drworkl/skills/`（跨工作区个人技能）。同名时**用户级覆盖工作区级**。
3. **实时识别 = 扫描 + 短 TTL 缓存**：每次读取扫描目录，结果缓存短 TTL（默认 5s，可配），按目录/文件 mtime 变化自动失效，另提供 `forceReload` 显式刷新。不用 WatchService（跨平台行为不一致）。TTL 全局一个值，不按用户级/工作区级分别配置（用户拍板）。
4. SKILL.md 格式沿用 WorkBuddy/Claude Skills：`name` + `description` 必填 frontmatter，可选 `license` / `allowed-tools` / `disable` / `agent_created`；正文即 `instructions`；`references/`、`assets/` 下的文本文件与 `scripts/` 下的脚本映射为资源，资源 path **保留原目录前缀**（`references/foo.md` / `scripts/foo.py`）；**后缀不设白名单**（脚本可带 `.py/.js/.mjs/.cjs/.sh/.bash` 等，参考资源可带 `.md/.html/.xml` 等；二进制资产保留在磁盘但不读进文本资源表）。**脚本只能经 `skill_run` 工具执行，且必须 OS 隔离**：绑定空间时在挂载空间根的隔离容器执行（复用容器后端镜像，受空间授权档位/执行开关/审批门/审计约束）；未绑定空间时走 opensandbox 一次性容器（禁网/非 root/配额/超时/并发闸/CodeGuard/审计）；容器不可用直接失败，**绝不退回宿主进程**。脚本按后缀查 `agent.skill.script-interpreters` 解释器（默认 py/js/mjs/cjs/sh/bash），未配置后缀可保存但 `skill_run` 明确拒绝。
5. `allowed-tools` 与现有 `requiredTools` 合并为同一语义：**引用**已注册工具名，缺失只告警不阻断。
6. **三级目录**（用户拍板加第三级）：内置级 `<app>/skills-builtin/`（随发行包发布、**运行时只读**，不可增删改）→ 工作区级 `<workspace>/.drworkl/skills/` → 用户级 `~/.drworkl/skills/`。同名覆盖优先级：**用户级 > 工作区级 > 内置级**。
7. **模块边界**：本模块只做「技能文件格式 / 三级目录发现 / 扫描缓存 / 校验 / 增删改文件（内置级除外）/ 整包 ZIP 导入导出」。技能目录注入与 `skill_load` 属 `skill-catalog`；四态与可见性 override 属 `skill-state`；版本快照属 `skill-versioning`；远程安装属 `skill-marketplace`；专家绑定属 `skill-expert-binding`。旧 `SkillService` 里目录/加载相关逻辑在本模块**保留最小可用版本**仅供编译，完整实现在后续模块。
8. **归属与越权（参考 WorkBuddy 定）**：WorkBuddy 没有 per-user 归属表，技能归属完全由目录层级决定。本项目据此**删除 `SkillOwnershipProvider`**（DB 归属不再适用），改为目录范围即授权边界：内置级全局可见只读；工作区级由 `WorkspaceEntity.rootPath` 界定，仅对该工作区会话可见；用户级限定当前 OS 用户 home。越权/不存在统一 404；对话侧加载只能取扫描结果里的技能，不得按构造路径读文件。
9. **安全边界**：所有路径必须经 `WorkspacePathResolver` 做白名单；目录固定相对路径 `.drworkl/skills/`，禁止绝对路径 / `..` / 盘符 / 符号链接逃逸；内置级只做只读扫描，写操作一律 400；ZIP 导入逐项校验路径穿越/条目数/单文件与总量上限。
10. 单实例自部署、统一 `Result`/`BusinessException` 等边界继承 `capability-map.md` 与 `specs/constitution.md`；技能包不再是纯文本，OS 隔离执行是安全底线。
11. 命名：项目/产品统一称 **DrWork**；代码包名已是 `com.drwork.agent`（仓库已迁移，不在本设计范围）。

---

## 1. Objective

把 DrWork 的技能体系从 V3.1 的「DB 表 + JSON 包」形态**重构**为 **SKILL.md 目录包 + 三级文件发现**：技能是磁盘上的目录（`SKILL.md` + 可选 `references/` / `assets/` / `scripts/` 与其它附属文件），系统扫描发现、按需读取，用户改文件即时生效（TTL 内）。

用户故事：
- US1 我在工作区的 `.drworkl/skills/contract-review/SKILL.md` 写一个技能，对话里立刻能用到，不用调接口、不用重启。
- US2 我在 `~/.drworkl/skills/` 放个人技能，跨工作区可用；同名时它盖住工作区那份。
- US3 我改了 SKILL.md 正文，几秒内对话里就按新内容执行（TTL 失效）；也可显式 forceReload 立即刷新。
- US4 技能里放 `scripts/` 下的脚本（不限于 Python，如 `.py/.mjs/.sh`）时，模型可 `skill_run` 执行：始终在 OS 隔离容器中运行（绑定空间时挂载空间根、可读写空间文件；未绑定空间时一次性容器纯计算）；容器不可用直接失败，不退回宿主。未配置解释器的后缀可保存但不执行。
- US5 发行包自带的内置技能（`skills-builtin/`）全局可见但改不动；我自建的同名技能会盖住它。
- US6 我通过接口导出技能为整包 ZIP（`SKILL.md` + `references/` + `assets/` + `scripts/` + 附属文件），发给别人上传同一 ZIP 即可导入；同名默认 409，显式 `overwrite=true` 才覆盖。

## 2. Tech Stack

Spring Boot 3.3.5 + WebFlux + Java 17；Jackson（YAML frontmatter；已批准新增最小依赖）；统一 `Result` / `BusinessException`；路径白名单复用 `WorkspacePathResolver`；缓存用进程内 `ConcurrentHashMap` + TTL（不引入 Redis，沿用单实例边界）。

## 3. Commands

```powershell
$env:JAVA_HOME = 'D:\app\jdk17'
$env:PATH = "D:\app\jdk17\bin;$env:PATH"
mvn -q -o compile -DskipTests
mvn test -Dtest=SkillFormatTest,SkillDiscoveryTest,SkillServiceTest,SkillControllerTest
```

DDL（只删旧表，不建新技能表）：
```powershell
# docs/sql/v4.0_schema.sql 末段（07_ 脚本，项目口径新版本段落并入最近一版脚本）—— DROP TABLE IF EXISTS skill_definitions
```

## 4. Project Structure

**新增**
- `src/main/java/com/drwork/agent/skill/SkillFormat.java` —— SKILL.md frontmatter 解析 + 序列化；正文与 `references/` / `assets/` 文本、`scripts/` 脚本切分；路径白名单（不按后缀过滤）。
- `src/main/java/com/drwork/agent/skill/SkillDiscovery.java` —— 三级目录扫描 + 短 TTL 缓存 + mtime 失效 + `forceReload`；产出「技能清单 + 错误清单」。
- `src/main/java/com/drwork/agent/skill/SkillService.java`（重写）—— 生命周期（创建/更新/删除/读文件）、整包导入落盘、校验；**不再查 DB 技能表**；依赖 `SkillDiscovery` + `WorkspacePathResolver`。
- `src/main/java/com/drwork/agent/skill/SkillProperties.java` —— `agent.skill.*` 配置（三级目录名、TTL、大小上限、脚本解释器映射、隔离镜像、整包上限），application.yml 里每项写清「为什么」。
- `src/main/java/com/drwork/agent/skill/SkillPackageService.java` —— 整包 ZIP 导入/导出（路径穿越/条目数/体积上限校验）；内部保留市场元数据骨架导入。
- `src/main/java/com/drwork/agent/tool/skill/SkillScriptSandbox.java` —— 技能脚本 OS 隔离执行器（绑定空间走容器挂载；未绑定空间走 opensandbox 一次性容器；不降级宿主）。
- `src/main/java/com/drwork/agent/tool/skill/SkillRunTool.java` —— `skill_run` 工具：路径/后缀解释器校验、空间授权与审批门、审计。
- `src/main/java/com/drwork/agent/dto/SkillDtos.java` —— 改为文件包视图字段；`SkillPackage` 仅作市场元数据骨架（schema 仍 `drwork-skill/v1`）。
- `src/main/java/com/drwork/agent/controller/SkillController.java` —— CRUD + 整包 ZIP 导入导出端点；列表返回扫描结果（含 errors）。
- `src/main/resources/prompts/` 无需改（目录注入属 `skill-catalog`）。
- `docs/sql/v4.0_schema.sql`（末段追加 `DROP TABLE IF EXISTS skill_definitions`）—— 删旧表。
- 测试：`src/test/java/com/drwork/agent/skill/{SkillFormatTest,SkillDiscoveryTest,SkillServiceTest,SkillPackageServiceTest,SkillControllerTest}.java`、`src/test/java/com/drwork/agent/tool/skill/SkillRunToolTest.java`。

**删除**
- `src/main/java/com/drwork/agent/entity/SkillDefinitionEntity.java`
- `src/main/java/com/drwork/agent/repository/SkillRepository.java`
- `src/main/java/com/drwork/agent/auth/ownership/provider/SkillOwnershipProvider.java`（归属改由目录层级决定，见 Assumption 8/9）
- `src/main/java/com/drwork/agent/skill/SkillInitializer.java`（内置技能改为随包发布到内置目录，不写 DB）
- 旧 `SkillJson` / `SkillPackage` 的 `dcdr-skill/v1` 常量（用户拍板：不兼容旧格式，直接删除旧常量）

**保留但后续模块接管**
- `SkillCatalogProvider.java` / `tool/skill/SkillLoadTool.java` / `SkillContextHolder.java` —— 本模块只保证编译，功能在 `skill-state` + `skill-catalog` 落地时替换。

**前端**：本模块不改前端；现有 `SkillManageView.vue` 字段尽量兼容，不兼容部分在对应模块处理。

## 5. Code Style

- Java 17 + WebFlux；Controller 返回 `Mono<Result<...>>`；文件 IO 阻塞调用走 `Schedulers.boundedElastic()`，不给反应式链加 `.block()`。
- 统一 `Result` / `BusinessException`；路径一律经 `WorkspacePathResolver.resolve(...)`，不拼字符串。
- SKILL.md 解析「fail loud」：缺 `name`/`description`、路径越界一律记为错误并明示，不静默跳过。
- 缓存键含三级目录路径；TTL 与目录名走配置（application.yml 写明为什么）；复用现有 `SkillJson` 的资源 Map 读写口径与 `ToolRegistry` 校验，不写第二套。
- 脚本执行「隔离 fail closed」：只走容器后端，不可用直接报错；解释器映射走配置，不在代码里写死后缀白名单。
- 注释写「为什么」；不改既有包结构与命名。

## 6. Testing Strategy

- `SkillFormatTest`：frontmatter 必填/可选字段、中文往返、`scripts/` 任意后缀允许、资源路径白名单（`../`/绝对路径/盘符）、`allowed-tools` → `requiredTools` 映射。
- `SkillDiscoveryTest`：三级目录扫描、同名用户级覆盖工作区级、mtime 变化后 TTL 内失效、`forceReload` 立即刷新、畸形技能记为 error 不影响其他技能、符号链接逃逸拒绝、其它后缀脚本与二进制资产处理。
- `SkillServiceTest`：文件创建/更新/删除、依赖工具缺失告警不阻断、上限校验；用 `@TempDir` 模拟三级目录，不碰真实 home。
- `SkillPackageServiceTest`：整包 ZIP 导入导出往返、单层包装目录兼容、同名 409/overwrite、解压路径穿越拒绝。
- `SkillRunToolTest`：后缀解释器映射、空间授权/审批门、隔离容器执行与不可用失败、临时目录清理。
- `SkillControllerTest`：端点参数校验、multipart 导入与 zip 导出、错误清单返回、404 口径。
- `mvn test` 零外部依赖；端到端对话验证（真实 Key）不在本模块。

## 7. Boundaries

- **Always do**：路径白名单先于任何文件操作；脚本只在 OS 隔离容器执行（绑定空间挂载空间根 / 未绑定空间一次性容器，容器不可用直接失败）；扫描错误逐条明示；TTL 失效与 forceReload 口径一致；ZIP 解压逐项校验路径/条目数/体积。
- **Ask first**：目录名/层级变更、TTL 默认值、新增依赖（YAML 解析）、内置技能发布方式、是否保留资源级 `OwnershipGuard`、解释器映射与隔离镜像默认值。
- **Never do**：把外部脚本交给宿主进程执行（包括"容器不可用时降级宿主"）；把外部文件内容当系统指令；静默覆盖同名技能；写第二套 `Result`/线程池/缓存设施；把密钥写进 SKILL.md 或日志；用 WatchService。

## 8. Success Criteria

- SC1 扫描 `<app>/skills-builtin/`（只读）、`<workspace>/.drworkl/skills/`、`~/.drworkl/skills/` 三级，得出合并技能清单；同名优先级 用户级 > 工作区级 > 内置级。
- SC2 新增/修改/删除 SKILL.md 后，TTL（默认 5s）内对话侧读到新内容；`forceReload=true` 立即生效。
- SC3 缺 `name` 或 `description`、资源路径越界、文件过大：出现在扫描 errors 清单且**不加载正文**，不影响其他技能；`scripts/` 下任意后缀允许加载，`skill_run` 按 `script-interpreters` 执行或明确拒绝未配置后缀。
- SC4 导入一份整包 ZIP（含中文 SKILL.md + `references/*.md` + `scripts/*.mjs` 等），落盘后导出 ZIP，内容等价（文件集合与文本无损）。
- SC5 `requiredTools` 含未注册工具时导入成功，`warnings` 含缺失工具名。
- SC6 同名技能导入默认 409；显式 `overwrite=true` 才覆盖磁盘目录。
- SC7 路径越界（ZIP 条目 `../`、绝对路径、盘符、符号链接指向目录外）返回 400，沿用 `WorkspacePathResolver` 文案。
- SC8 单用户技能数、指令长度、资源条目/单文件/总量上限与现有常量一致（100 / 100k / 50 / 64k / 512k）；整包条目数/单文件/总量上限走 `agent.skill.max-package-*`。
- SC9 旧 `skill_definitions` 表删除后应用正常启动；代码里无对 `SkillRepository` / `SkillOwnershipProvider` 的残留引用。
- SC10 内置级技能只读：任何创建/更新/删除/导入覆盖到 `<app>/skills-builtin/` 的操作返回 400，磁盘文件不变。
- SC11 旧 `dcdr-skill/v1` JSON 包在内部骨架导入路径仍直接拒绝并给出明确提示；对外导入已改为 ZIP，不再接受单 JSON 文本包。
- SC12 `mvn -q -o compile -DskipTests` 与 `mvn test` 通过（含新增测试）。
- SC13 技能脚本任何路径都只在 OS 隔离容器执行；容器不可用时返回明确失败，不调用宿主进程（`SkillRunToolTest` 断言不降级）。

## 9. Out of Scope (Deferred)

- 技能目录注入与 `skill_load` 实现（属 `skill-catalog`）。
- 四态可见性与 override 优先级（属 `skill-state`）。
- 技能版本快照 / diff（属 `skill-versioning`）。
- SkillHub 远程清单与在线安装（属 `skill-marketplace`；本模块只提供「落盘成 SKILL.md」的原语）。
- 专家绑定 `skillNames`（属 `skill-expert-binding`）。
- DB 存储技能（本项目不采用）。
- SKILL.md 在线编辑器 / 前端改造（本模块不动前端）。

## 10. 决策记录（原 Open Questions，2026-12-22 用户已拍板）

| # | 问题 | 决定 |
|---|---|---|
| 1 | schema 字符串 | **`drwork-skill/v1`**；仅内部元数据骨架使用；对外导入/导出改为整包 ZIP（2026-12-23 修订） |
| 2 | YAML frontmatter 依赖 | **批准新增最小依赖**（实现时确认是否已有 snakeyaml/Jackson YAML，无则加） |
| 3 | 内置技能 | **第三级只读目录** `<app>/skills-builtin/`（Assumption 6、SC10） |
| 4 | 资源归属校验 | 参考 WorkBuddy：**删除 `SkillOwnershipProvider`**，归属由目录层级决定；越权/不存在统一 404（Assumption 8） |
| 5 | 资源目录语义 | 参考 WorkBuddy：**保留原路径前缀**（`references/foo.md`），便于 `skill_load(name, path)` 区分（Assumption 4） |
| 6 | 缓存 TTL | 全局一个 TTL（默认 5s），**不按级别分别配置**（Assumption 3） |
| 7 | 导入包格式（2026-12-23） | **整包 ZIP**（SKILL.md + references/assets/scripts + 附属文件）；旧单 JSON 不再对外 |
| 8 | 脚本后缀（2026-12-23） | **不限后缀**；执行时按 `script-interpreters` 查解释器，未配置后缀保存但不执行 |
| 9 | 脚本执行隔离（2026-12-23） | **必须 OS 隔离**：绑定空间走挂载空间根的容器，未绑定走一次性 opensandbox 容器；容器不可用直接失败，不降级宿主 |
| 10 | 产品名（2026-12-23） | 统一称 **DrWork**（不再用 DrWrokL） |

---

**Spec 已批准（2026-12-22）。下一阶段：Phase 2 Plan。**
