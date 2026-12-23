# Tasks: skill-core

> 对应 `plan-skill-core.md`（已批准 2026-12-22）与 `SPEC-skill-core.md` V1（已批准）。
> 阶段：Phase 3。每任务 ≤5 文件、单会话可完成、带验证步骤；按依赖排序。

## 删除范围决定（请在门禁确认）

用户拍板「不要的就删掉」。核实引用链后按下列口径执行：

| 类别 | 类 | 处理 |
|---|---|---|
| 纯 DB 类（删） | `SkillDefinitionEntity` / `SkillRepository` / `SkillOwnershipProvider` / `SkillInitializer` | **删除**，不留壳不建 stub |
| 下游实现（保留对外 API，改文件口径） | `SkillCatalogProvider` / `SkillPackageService` / `SkillMarketService` | 功能仍需要；把内部 DB 读写改为经 `SkillDiscovery` 的文件读写。**对外被调用的签名不变**（`SkillCatalogProvider` 只需保持 `skillPrompts(userId, List<String>)`；`catalog(...)` 仅内部调用可改类型） |
| 编排层（不动） | `AgentOrchestrator` / `ContextUsageService` / `ChatRequest` / `ToolRegistry` / `SkillLoadTool` / `SkillContextHolder` / `SkillMarketController` / `SkillMarketDtos` | 依赖的是下游 API，签名不变则零改动 |

> 若你希望把三个下游类也一并删除、由后续模块重建，请在批准时说明——那会额外牵连 8 个编排层/市场文件，需重新排任务。

---

## 任务清单

- [ ] **T1 配置 + DTO + SKILL.md 解析器**
  - Acceptance：`SkillProperties` 绑定 `agent.skill.*`（三级目录、TTL=5s、上限、解释器映射、隔离镜像、整包上限）；`SkillDtos` 含 `SkillItem`/`SkillError`/`SkillList`/`SaveSkillRequest`/`SkillPackage`（市场骨架 schema=drwork-skill/v1）；`SkillFormat` 解析 frontmatter（name/description 必填）+ 正文 + `references/`/`assets/`/`scripts/` 资源，**不按后缀过滤**、资源路径越界拒绝，旧 `dcdr-skill/v1` 拒绝。
  - Verify：`mvn -o test -Dtest=SkillFormatTest`（中文往返、其它后缀允许、路径白名单、schema 拒绝全绿）；`application.yml` 每段有「为什么」注释。
  - Files: `skill/SkillProperties.java`, `dto/SkillDtos.java`, `skill/SkillFormat.java`, `test/.../SkillFormatTest.java`, `src/main/resources/application.yml`

- [ ] **T2 三级目录发现 + 缓存**
  - Acceptance：`SkillDiscovery.list(forceReload)` 扫 `<app>/skills-builtin/`（只读）、`<ws>/.drworkl/skills/`、`~/.drworkl/skills/`；同名优先级 USER > WORKSPACE > BUILTIN；TTL 缓存 + mtime 快照失效 + `forceReload` 立即刷新 + `invalidate()`；畸形技能进 errors 不影响其他；路径经 `WorkspacePathResolver`。
  - Verify：`mvn -o test -Dtest=SkillDiscoveryTest`（SC1/SC2/SC10 断言：三级合并、mtime 失效、内置只读、软链接逃逸拒绝）。
  - Files: `skill/SkillDiscovery.java`, `test/.../SkillDiscoveryTest.java`

- [ ] **T3 重写 SkillService（文件 CRUD + 整包落盘）**
  - Acceptance：按 name 在**用户级**（`~/.drworkl/skills/`，用户拍板默认落点）创建、在原目录（按 `discovery.dirOf(name)` 定位）更新/删除 SKILL.md 目录；内置级写操作 400（`BUILTIN_SKILL_IMMUTABLE`）；整包导入默认同名 409、`overwrite=true` 才覆盖；`requiredTools` 缺失告警不阻断；沿用现有大小/数量上限常量；写完 `invalidate()`；不做归属 DB 校验。
  - Verify：`mvn -o test -Dtest=SkillServiceTest`（SC4~SC9、SC11 断言）。

- [ ] **T4 重写 SkillController + SkillPackageService（整包 ZIP 导入导出）**
  - Acceptance：列表 `GET /api/skills` 带 `forceReload` 且返回 `SkillList{items,errors}`；CRUD/import(multipart zip)/export(zip 流) 按新 DTO；`SkillPackageService` 提供整包导入导出（保留内部骨架导入给 `SkillMarketController`）；内置级操作 400；越权/不存在 404；统一 `Result`/`BusinessException`。
  - Verify：`mvn -o test -Dtest=SkillControllerTest,SkillPackageServiceTest`（SC7、SC9、SC10、ZIP 往返断言）；`mvn -q -o compile -DskipTests` 通过。
  - Files: `controller/SkillController.java`, `skill/SkillPackageService.java`, `test/.../SkillControllerTest.java`, `test/.../SkillPackageServiceTest.java`

- [ ] **T4.5 技能脚本 OS 隔离执行**
  - Acceptance：`SkillRunTool` 不再调用宿主 `WorkspaceExecService`；绑定空间经 `SkillScriptSandbox` 走容器挂载，未绑定走 opensandbox 一次性容器；容器不可用直接失败不降级；后缀按 `script-interpreters` 映射解释器，未配置后缀明确拒绝；审批门/空间授权/审计保留。
  - Verify：`mvn -o test -Dtest=SkillRunToolTest`（隔离执行、不可用失败、非 Python 后缀、审批门断言）。
  - Files: `tool/skill/SkillRunTool.java`, `tool/skill/SkillScriptSandbox.java`, `tool/sandbox/OpenSandboxService.java`, `test/.../SkillRunToolTest.java`

- [ ] **T5 下游三个类改文件口径（保持 API）**
  - Acceptance：`SkillCatalogProvider` 唯一被外部调用的 `skillPrompts(userId, List<String>)` **签名不变**（编排层 `AgentOrchestrator:4518` 调用它）；内部 `catalog(...)`/`manualFragment(...)` 改收 `List<SkillItem>`（仅内部调用，可自由改）；`SkillMarketService` 的「引入到本地」改为落盘 SKILL.md，去掉 `SkillRepository` 字段；三者均无 `SkillDefinitionEntity`/`SkillRepository` 引用。
  - Verify：`grep -rl "SkillDefinitionEntity\|SkillRepository" src/main/java` 仅命中待删的 4 个类自身；`mvn -q -o compile -DskipTests` 通过（SC9/SC12）。
  - Files: `skill/SkillCatalogProvider.java`, `skill/market/SkillMarketService.java`, `skill/market/SkillMarketDtos.java`（如需适配）, `dto/SkillMarketDtos.java`

- [ ] **T6 删除旧 DB 类 + SQL + 内置技能目录**
  - Acceptance：删除 `SkillDefinitionEntity`/`SkillRepository`/`SkillOwnershipProvider`/`SkillInitializer`；`ResourceType.SKILL` 同步移除（落地核实：`OwnershipRegistry` 要求每个 `ResourceType` 都有 Provider，留着无 Provider 会启动失败）；`DROP TABLE IF EXISTS skill_definitions` 按项目口径并入 `docs/sql/v4.0_schema.sql` 末段（07_ 脚本，不另开 v4.1 文件）；内置技能 SKILL.md 随包发布到 `skills-builtin/`（从旧 `SkillInitializer` 内容迁移格式，非数据迁移）。
  - Verify：`mvn -q -o compile -DskipTests` 与 `mvn test` 全绿（SC9/SC12）；应用启动正常、无残留引用。
  - Files: `entity/SkillDefinitionEntity.java`(del), `repository/SkillRepository.java`(del), `auth/ownership/provider/SkillOwnershipProvider.java`(del), `skill/SkillInitializer.java`(del), `ResourceType.java`(改), `docs/sql/v4.0_schema.sql`(追加)

- [ ] **T7 测试清理 + 文档同步**
  - Acceptance：删除/改写引用旧 DB 类型的测试（`SkillInitializerTest`、`SkillJsonTest` 中失效部分、`SkillCatalogProviderTest`、`SkillServiceValidationTest`）；`docs/03-设计与实现/05-专家与技能体系.md` 状态改为「重构中」，指向本 spec；`docs/sql/README.md` 索引补 v4.1。
  - Verify：`mvn test` 全绿（无编译错误、无被删类引用）；文档与 spec 口径一致。
  - Files: `test/.../SkillInitializerTest.java`, `test/.../SkillJsonTest.java`, `test/.../SkillCatalogProviderTest.java`, `docs/03-设计与实现/05-专家与技能体系.md`, `docs/sql/README.md`

---

## 依赖顺序

```
T1 → T2 → T3 → T4 → T5 → T6 → T7
```

T1/T2 是地基；T3/T4 依赖前两者；T5 依赖 T3 的新 API；T6 必须在 T5 之后（引用清理完才能删类）；T7 收尾。

## 验证检查点汇总

| 检查点 | 命令 | 覆盖 SC |
|---|---|---|
| T1 | `mvn -o test -Dtest=SkillFormatTest` | SC3, SC4, SC11 |
| T2 | `mvn -o test -Dtest=SkillDiscoveryTest` | SC1, SC2, SC10 |
| T3 | `mvn -o test -Dtest=SkillServiceTest` | SC4~SC9, SC11 |
| T4 | `mvn -o test -Dtest=SkillControllerTest` + compile | SC7, SC9, SC10 |
| T5 | grep 残留 + compile | SC9, SC12 |
| T6 | compile + `mvn test` | SC9, SC12 |
| T7 | `mvn test` + 文档评审 | 全部 |

---

**请批准任务清单（尤其是开头「删除范围决定」）；批准后进入 Phase 4 Implement，逐任务执行。**
