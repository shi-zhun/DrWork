# Plan: skill-core

> 对应 `SPEC-skill-core.md` V1（已批准 2026-12-22）。只覆盖地基模块；四态/目录注入/版本/市场/专家绑定各走自己的 spec+plan。
> 契约（端点路径、DTO 字段、目录名、TTL 默认值）在人工批准后冻结。

---

## 1. 关键决定

| # | 决定 | 备选 | 为什么 |
|---|---|---|---|
| D1 | 技能运行时真相 = 磁盘 SKILL.md 目录包；DB 不存正文 | DB 存正文 + 文件只做交换 | 用户拍板「实时识别」；改文件即时生效是核心诉求，DB 方案要同步两层必然漂移 |
| D2 | 三级目录：内置（只读）→ 工作区 → 用户；同名后者覆盖前者 | 只做两级；内置塞用户级 | 用户拍板加第三级只读；内置技能随包发布、运行时不可改，塞用户级会与用户技能混淆 |
| D3 | 发现 = 扫描 + 单 TTL 缓存（默认 5s）+ mtime 失效 + `forceReload` | WatchService；纯实时无缓存 | WatchService 跨平台行为不一致（尤其 Windows）；缓存避免高频请求反复读盘 |
| D4 | 归属 = 目录层级即边界；删 `SkillOwnershipProvider` | 归属改接文件 DB 映射 | WorkBuddy 无 per-user 技能归属表；工作区级由 `WorkspaceEntity.rootPath` 界定、用户级由 OS home 隔离，再建映射表是第二套真相 |
| D5 | 所有文件访问经 `WorkspacePathResolver.resolve(workspace, rel, intent)` | 直接 `Files.*` + 自己校验 | 项目硬约束；它已含绝对路径/盘符/`..`/软链接逃逸/敏感路径六道校验，重写等于白写 |
| D6 | SKILL.md frontmatter 解析优先复用 Spring Boot 传递依赖里的 snakeyaml | 自己写正则解析；新增专门 YAML 库 | frontmatter 是 YAML 子集，手写解析迟早出边界 bug；先确认依赖树里已有的库，没有再按已批准的最小依赖加 |
| D7 | 路径前缀保留（`references/foo.md`） | 展平成 flat key | WorkBuddy 同口径；后续 `skill_load(name, path)` 可按前缀区分「加载进上下文」与「输出用资源」 |
| D8 | schema `drwork-skill/v1`，旧包直接拒 | 兼容转换 | 用户拍板不兼容；转换逻辑会常驻，且旧格式语义与新文件包不一致 |
| D9 | Controller 用 `ownershipGuard.currentContext().flatMap(ctx -> onBlocking(...))` | `Mono.fromCallable + boundedElastic` | 与项目既有 Controller 同构，减少风格分叉 |
| D10 | 文件 IO 放 `onBlocking(...)`（boundedElastic），不给反应式链加 `.block()` | 在事件循环线程直接读 | WebFlux 硬约束；技能扫描读盘是阻塞操作 |
| D11 | 对外导入/导出 = 整包 ZIP；内部市场骨架保留 `SkillPackage` | 单 JSON 文本包；目录直传 | 2026-12-23 用户拍板；对齐 WorkBuddy 市场整包（含 scripts/references/assets） |
| D12 | 脚本后缀不限，执行时按 `script-interpreters` 映射解释器 | 仅 `.py`；安装时按后缀拒绝 | 2026-12-23 用户拍板；市场包会带 `.mjs/.sh/.js` 等；未配置后缀保存但不执行 |
| D13 | 脚本必须 OS 隔离：绑定空间走容器挂载、未绑定走 opensandbox 一次性容器；不可用直接失败 | 绑定空间走宿主 `WorkspaceExecService`；`auto` 降级宿主 | 2026-12-23 用户拍板「必须 OS 隔离」；宿主执行等于把外部脚本直接交给宿主进程 |

---

## 2. 数据流

```
GET /api/skills?forceReload=<bool>   （workspaceId 来自会话归属上下文）
  └─ ownershipGuard.currentContext()
       └─ onBlocking:
            requireOwned(workspace)  → resolver.resolveForWorkspace(...)  // 三级根路径白名单
            → SkillDiscovery.list(forceReload):
                 cache hit & mtime 未变 → 直接返回
                 否则扫三级:
                   <app>/skills-builtin/*/SKILL.md   → 只读, source=BUILTIN
                   <ws>/.drworkl/skills/*/SKILL.md   → source=WORKSPACE
                   ~/.drworkl/skills/*/SKILL.md      → source=USER
                 每份: SkillFormat.parse → 校验(name/description/scripts/路径/后缀/大小)
                 合法者按 name 分组合并（USER > WORKSPACE > BUILTIN）
                 非法者进 errors 清单（不加载正文）
                 写缓存（TTL + 各级目录 mtime 快照）
            → Result.success(SkillList{items, errors})

POST /api/skills  （创建：默认写文件到用户级 `~/.drworkl/skills/<name>/`）
  └─ onBlocking:
       verify name → resolver.resolve(workspace, ".drworkl/skills/<name>", WRITE)
       → 目录不存在抛 SKILL_EXISTS(409)
       → SkillFormat.serialize(req) → Files.createDirectories + write SKILL.md + references/assets 文本
       → SkillDiscovery.invalidate()  // 写完立即失效缓存，不等 TTL
       → Result.success(view)

PUT /api/skills/{name} / DELETE /api/skills/{name}
  └─ 同上；若解析到内置级 → 400 BUILTIN_SKILL_IMMUTABLE（磁盘不动）

POST /api/skills/import（multipart file=.zip + overwrite）
  └─ onBlocking:
       SkillPackageService.importZip: 解压到临时目录（校验路径穿越/条目数/体积）→ 定位 SKILL.md（根或唯一子目录）
       → SkillService.importExtracted: 校验 → 同名默认 409 / overwrite 替换（内置级 400）→ 落盘 → invalidate

GET /api/skills/{name}/export
  └─ onBlocking:
       SkillPackageService.exportZip: 打包技能目录全部文件（SKILL.md + references/assets/scripts + 附属文件）→ zip 字节流
```

**只读保证**：内置级链路不出现 `Files.write/delete/create`；SC10 靠这条 + 测试断言落地。

---

## 3. 文件清单

**新建（6）**
| 文件 | 职责 | 行数上限 |
|---|---|---|
| `skill/SkillFormat.java` | SKILL.md frontmatter 解析/序列化、正文与资源切分、校验（不限后缀） | ≤ 300 |
| `skill/SkillDiscovery.java` | 三级目录扫描 + TTL 缓存 + mtime 失效 + forceReload + 合并优先级 | ≤ 300 |
| `skill/SkillProperties.java` | `@ConfigurationProperties("agent.skill")`：三级目录、TTL、上限、解释器映射、隔离镜像、整包上限 | ≤ 120 |
| `skill/SkillPackageService.java` | 整包 ZIP 导入/导出（含解压安全校验） | ≤ 300 |
| `tool/skill/SkillScriptSandbox.java` | 脚本 OS 隔离执行（容器挂载 / 一次性容器） | ≤ 160 |
| `dto/SkillDtos.java`（重写） | `SkillView` / `SkillList` / `SaveSkillRequest` / `SkillPackage` | ≤ 250 |
| `docs/sql/v4.0_schema.sql`（末段追加） | `DROP TABLE IF EXISTS skill_definitions` | ≤ 10 |
| `test/.../SkillFormatTest.java`、`SkillDiscoveryTest.java` | 解析/扫描单测 | 各 ≤ 300 |

**重写（2）**
| 文件 | 改动 |
|---|---|
| `skill/SkillService.java` | 从 DB CRUD 改为文件 CRUD + 整包落盘；依赖 `SkillDiscovery` + `WorkspacePathResolver` |
| `controller/SkillController.java` | 端点改为按 name 操作；列表带 forceReload；导入 multipart zip / 导出 zip 流 |
| `tool/skill/SkillRunTool.java` | 脚本执行工具：后缀解释器校验、空间授权/审批门、审计；执行委托 `SkillScriptSandbox` |

**删除（4）**
`entity/SkillDefinitionEntity.java`、`repository/SkillRepository.java`、`auth/ownership/provider/SkillOwnershipProvider.java`、`skill/SkillInitializer.java`（内置技能改随包发布到 `skills-builtin/`）

**保留待后续模块接管（3）**
`SkillCatalogProvider.java`、`tool/skill/SkillLoadTool.java`、`skill/SkillContextHolder.java` —— 本模块只保证编译通过，不改行为。

**配置（1）**
`src/main/resources/application.yml` 加 `agent.skill.*` 段，每项注释写「为什么」（含 TTL 默认 5s 的理由、三级目录各自的用途）。

**前端**：本模块不动。

---

## 4. DTO 形状（待批准后冻结）

```java
record SkillItem(
    String name,            // frontmatter.name
    String displayName,
    String description,
    String source,          // BUILTIN / WORKSPACE / USER
    List<String> requiredTools,
    List<String> resourcePaths,   // 保留原前缀 references/foo.md
    boolean editable        // 内置级 false；其余 true
) {}

record SkillError(String dir, String path, String message) {}

record SkillList(List<SkillItem> items, List<SkillError> errors) {}
```

`SkillView`（详情）额外含 `instructions` + `resources`，与现有前端字段尽量兼容；`SkillPackage.schema = "drwork-skill/v1"`。

---

## 5. 风险与缓解

| 风险 | 缓解 |
|---|---|
| 用户手改 SKILL.md 引入语法错误 | SkillFormat.parse 失败进 errors 清单，不阻断其他技能；列表明示错误路径 |
| 缓存与磁盘不一致（TTL 内读到旧内容） | mtime 快照比对，变化即失效；写完立即 `invalidate()`；`forceReload` 兜底 |
| 三级同名冲突 | 固定优先级 USER > WORKSPACE > BUILTIN；测试钉住覆盖顺序 |
| 符号链接逃逸出 skills 目录 | 全部经 `WorkspacePathResolver`（含 `toRealPath` + 逐级软链接校验） |
| 内置技能被误改 | 内置级写操作统一 400；扫描时只读；测试断言磁盘文件 hash 不变 |
| YAML 依赖缺失 | 先查 `mvn dependency:tree` 是否有 snakeyaml；无则加最小依赖（已批准）并在 yml 注释说明 |
| 旧技能数据丢失 | 用户拍板旧数据全删；`v4.0_schema.sql（末段追加）` 删表前不需要导出脚本（如有需要另行确认） |
| 文件 IO 阻塞事件循环 | Controller 统一 `onBlocking(...)`；Service 内同步实现；SC12 编译测试覆盖 |

---

## 6. 实施顺序与验证检查点

1. **T1 配置 + DTO + 解析器**：`SkillProperties` + `SkillDtos` + `SkillFormat` + `SkillFormatTest`
   - Checkpoint：`mvn -o test -Dtest=SkillFormatTest` 通过；SC3/SC4/SC11 有断言（中文往返、`scripts/` 拒绝、旧 schema 拒绝）
2. **T2 发现层**：`SkillDiscovery` + `SkillDiscoveryTest`
   - Checkpoint：`mvn -o test -Dtest=SkillDiscoveryTest` 通过；SC1/SC2/SC10 有断言（三级优先级、mtime 失效、内置只读）
3. **T3 服务层**：重写 `SkillService` + `SkillServiceTest`
   - Checkpoint：`mvn -o test -Dtest=SkillServiceTest` 通过；SC5/SC6/SC8/SC9 有断言
4. **T4 端点 + 删旧表**：重写 `SkillController` + `SkillControllerTest` + `v4.0_schema.sql（末段追加）` + 删 4 个旧类
   - Checkpoint：`mvn -q -o compile -DskipTests` 与 `mvn test` 通过；SC7/SC9/SC10/SC12 有断言
5. **T5 配置文档**：application.yml 的 `agent.skill.*` 段 + 更新 `docs/03-设计与实现/05-专家与技能体系.md`（状态改为「重构中」并指向本 spec）
   - Checkpoint：配置评审（人工）；文档与 spec 一致

每步完成人工过一次再进入下一步。

---

## 7. 决策落到计划的影响

- D1（文件为真相）：T2/T3 全部按文件系统设计；若改回 DB，T2/T3 重写，需重新批准。
- D2（三级只读）：T2 扫描多一级；T3 写操作多一道内置级拒绝；若砍第三级，T2/T3/T4 各减一处分支。
- D4（删归属 provider）：T4 删 4 个旧类；若改成文件归属映射，T4 多一个新类和测试。
- D6（YAML 依赖）：T1 第一步先查依赖树；若无且不允许新增，frontmatter 解析需换方案并重批。

---

**请批准计划或指出要改的 D 决定；批准后进入 Phase 3 Tasks。**
