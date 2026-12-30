# tests/seeds —— 功能验收的种子数据脚本

配套规范：`dev-skills/requirement-delivery.md`。

用途：AI 完成功能后，用**真实接口**把平台置成「打开页面就能看到这个功能」的状态，让用户能直接点、直接看，AI 也能据此在浏览器里走查。

## 约定（必须遵守）

| 项 | 要求 |
|---|---|
| 命名 | `tests/seeds/<feature>.mjs`，一个功能一个脚本 |
| 公共工具 | 从 `../lib/seed-kit.mjs` 导入 `createSeedKit` |
| 数据前缀 | 所有对象名/标题/内容统一 `demo-` 开头；先 `kit.purgeDemo()` 再创建，**幂等可重复跑** |
| 写法 | **只走真实 HTTP 接口**，不直接写数据库（绕过业务校验的数据不可信） |
| 凭据 | 只从 `TEST_USER` / `TEST_PASS` 环境变量读取；禁止写进脚本、日志、报告或回答 |
| 收尾 | 打印：创建了哪些对象、数量、以及「左侧图标轨 → 哪个页签 → 找哪个名字」 |
| 数据去留 | 保留在库里供用户查看，**体验结束后不要清掉**；重跑脚本会先清同前缀旧数据 |

## 用法

```bash
# 账号从环境变量读取；未设置时自动回落到仓库根目录 .env 里的 TEST_USER / TEST_PASS
node tests/seeds/demo-knowledge-agent.mjs
# 可选：指定后端地址
node tests/seeds/demo-knowledge-agent.mjs --base http://127.0.0.1:8080
```

## 已有脚本

| 脚本 | 造什么 | 页面入口 |
|---|---|---|
| `demo-knowledge-agent.mjs` | 演示知识库（含样例文档）+ 演示专家 + 挂载知识库的对话会话 | 左侧「知识库」/「专家」/「对话」 |
