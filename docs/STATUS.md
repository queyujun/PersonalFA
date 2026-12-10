# 盈睿伴 · 进度与续接说明（STATUS）

> 给「下一次会话」看的交接文档。优先阅读下面的续接入口；后文排查过程中的旧状态不代表当前状态。

## 下次会话续接入口（2026-12-10，陈旧判据改为周期模型 + 页脚数据时间戳）

- **陈旧的判定改为「周期 + 发布滞后」，不再用固定天数。** 用户的疑问是对的：年度拍卖（PJM）用 60 天阈值，一年里有 10 个月在误报；月度且滞后两个月的 EIA 用 45 天阈值，半个周期在误报。
  - `MetricSpec` 用 `cadence_days` + `publication_lag_days` 取代原来的 `freshness_days`，新增 `max_age_days` 属性（二者之和）。
  - 现行阈值：行情 3–4 天 · 周度利差 9 天 · CoreWeave 个券 30 天 · EIA 91 天（31+60）· 季度财报 137 天（92+45）· PJM 年度拍卖 410 天（365+45）。
  - 实测：EIA（asOf 2026-10-31）不再误报；PJM（2025-07-22，504 天 > 410）与 GEV/订单增速（2026-06-30，163 > 137）仍判陈旧——这三条是真的落后了一期。
- **App 页脚新增「数据更新时间」列表**（`CapexDataTimes`）：逐项列出每个指标自身的 `as_of`，小字右对齐。用户能直接看出哪些是当日行情、哪些是上一季财报。
- 测试：服务端 **129 passed**（新增周期判据 6 项：年度不误报、超周期判陈旧、月度容滞后、季报落后一季、日频仍快速陈旧）。

## 上一批续接入口（2026-12-10，降级可见性：状态语义 + 诊断码 + App 告警）

- **背景**：用户问「源站格式变了，云端还能继续分析吗？不能的话 App 同步时能否提醒？」核对后确认数据不会被写坏（拿不准就不填、保留旧值、绝不编数），但**失败是静默的**——并发现一个真实缺陷。
- **修掉的缺陷：`status` 只看「指标在不在」，不看新鲜度。** `merge_sources` 会把上一份快照的旧值填进 metrics，于是所有源全挂的当天照样写 `status: ok`。改为按「本次是否取到新数据」判定：
  - `failed` — 一条新数据都没取到（全部沿用旧值）
  - `partial` — 有 missing/stale 告警，或有源失败
  - `ok` — 无告警且所有源正常
  - `merge_sources` 相应改为返回 `(merged, layers, warnings, source_status, fresh_count)`。
- **诊断码**（区分「源站改版」与「网络抖动」）：
  - FRED：`fred_parse_empty:<ID>` / `fred_http_error:<ID>:<Exc>` / `fred_parse_error:...`
  - 腾讯：`tencent_parse_empty:<symbol>` / `tencent_error:<symbol>:<Exc>`
  - OpenRouter：`openrouter_no_pricing` / `openrouter_error:<Exc>`
  - EIA：`eia_schema_drift:<列名>` / `eia_no_operating_sheet` / `eia_no_published_file` / `eia_download_error:<Exc>` / `eia_parse_empty`；`_compute_with_reason` 负责给出原因，`_parse_workbook` 返回 `(结果, 原因)`。
- **App 侧告警（用户要求：同步时直接显示）**：
  - `CapexPayload` 新增可选 `remoteStatus`（旧行缺省 null，可解码），由 `CapexRemoteMapper` 从远端 `status` 映射。
  - 页面顶部新增 `CapexAlertBanner`：status=failed 时提示「本次未取到任何新数据」；有告警时显示「N 项缺失 · M 项陈旧」。
  - `MetricCell` 对 `stale` 指标显示「陈旧」标记（错误色）。
  - 三语文案：`capex_alert_title` / `capex_alert_failed` / `capex_alert_counts` / `capex_stale_marker`。
- 测试：服务端 **123 passed**（新增状态语义 3 项、EIA schema 漂移 2 项）；App 侧新增 `remoteStatus` 映射 1 项。

## 上一批续接入口（2026-12-09，EIA 改为确定性源 — 六个半自动字段全部自动）

- **六个半自动字段现在 6/6 全自动**，最新快照 `snap_20261209_03`（status ok，17 个指标）。
- **EIA 之前判错、已修正**：`eia.gov/electricity/data/eia860m/xls/*.xlsx` 并不是被反爬拦截——页面把**未发布的月份**写成 HTML 注释占位（`<!--<tr>…-->`），请求那些路径才会 301 到首页。剥掉注释后取最新已发布月份即可正常下载（14 MB）。
- **新增 `app/sources/eia.py`（确定性源，不走搜索/LLM）**：
  - 解析索引页 → 剥 HTML 注释 → 取最新已发布月份文件
  - openpyxl `read_only` 流式解析 `Operating` / `Retired` 两表
  - **净新增**口径（用户 2026-12-09 确认）：`Σ Operating 铭牌容量 − Σ Retired 铭牌容量`（同一年月），除以 1000 得 GW
  - 净值为负时按 0 记（注册表下限），真实差额写进 `note`
  - 月度节流：已有值且 as_of 在 20 天内不重复下载
- 实测：`eia_monthly_additions = 4.275 GW`（2026-10，58 台新增 / 3 台退役），下载+解析约 14.5 秒。
- 配套调整：`metric_codes` 里 EIA 改为 `searchable=False`；`fetch_official` 增加 `previous` 参数；**调度容器 mem_limit 256m → 512m**（openpyxl 解析 14 MB 需要余量）。
- 测试：服务端 **118 passed**（新增 EIA 11 项：注释剔除、最新月份选取、净额计算、跨月退役不计入、缺 Retired 表、12 月末、负值归零）。

## 上一批续接入口（2026-12-09，折旧字段 + 清除手动值 + PJM 自动抓取）

- **DB v15 → v16**：`holdings` 只新增 1 个可空列 `depreciable INTEGER`（`ALTER TABLE ADD COLUMN`）。旧行该列为 NULL，读取后视为「不折旧」，估值与升级前完全一致。**年折旧率复用 `annualRatePercent`、折旧起算日复用 `startDateEpochMs`**（这两个字段原本只被存款使用，其他类目下为空），因此没有再加列。
- **折旧（其他/MISC）**：`HoldingValue.depreciatedValue` 用直线法 `原值 × (1 − 年折旧率 × 已过年数)`，下限 0，按 365 天/年折算（与存款计息同口径）。表单在「其他」下新增开关 + 年折旧率 + 起算日；校验要求开启时率在 (0,100] 且必须有起算日。备份 `BackupHolding` 同步加该字段（缺省 null，旧备份兼容）。
- **清除手动值**：`saveManual(values: Map<String, Double?>)`，值 `null` = 清除。录入面板**留空即清除**，且只清 `method == "manual"` 的值（云端/自动值不受影响）；清除后下次同步即可由云端补上。
- **PJM 已可自动抓取**：新增 PDF 解析（pypdf，前 20 页），PJM BRA 报告里原文是「all prices cleared at the cap ($329.17)」。身份词补上 `cleared`/`BRA` 词形（原来只认 `clearing`，漏掉了 "cleared"）。实测 `pjm_capacity_price` = **329.17 $/MW-day**（asOf 2025-07-22）。
- **EIA 仍为手动**：`eia.gov/electricity/data/eia860m/xls/*.xlsx` 的任何下载都返回 HTML 拦截页（试过浏览器 UA、Referer、Accept），拿不到表格。要自动需无头浏览器或 EIA API key；该指标月度更新，手填成本低。
- **当前自动填充率 5/6**：coreweave_ytm / cloud_operating_margin / gev_backlog / ex_frontier_order_growth / pjm_capacity_price 全部可自动；仅 eia_monthly_additions 需手动。快照 `snap_20261209_02`。
- 测试：服务端 **107 passed**（新增 PDF 提取、PJM 身份词）；App 侧新增折旧估值 7 项 + 15→16 迁移 2 项 + 清除手动值 3 项。
- **未提交**：本轮 App 改动（折旧 + 总览改版）与服务端改动均待真机验收后提交。

## 上一批续接入口（2026-12-09，搜索抽取命中率 1/6→4/6）

- **云端服务线上实测**：六个半自动字段的自动填充率从 1/6 提升到 **4/6**，最新快照 `snap_20261209_01`（status ok，15 个指标 = 11 自动 + 4 搜索）。
- 实测取值：`coreweave_ytm` 15.58%（bondfish USU2069EAB66，9% Feb 2031，引文 `Yield: 15.58%`）· `cloud_operating_margin` 37.81%（stockanalysis AWS 分部表，2026-09-30）· `gev_backlog` $176B（GE Vernova 官方财报稿）· `ex_frontier_order_growth` 18%（zandigital 博客，置信度 0.6，来源质量较弱）。
- **口径变更**：`cloud_operating_margin` 定为 **只取 AWS 分部营业利润率**（原「AWS/Azure/GCP 收入加权平均」不是任何一篇文章里的现成数字，永远搜不到）。
- 四个关键修复（都有测试）：
  1. **身份词来源放宽**：拒绝词只查「引文 + 出处 URL」（严格），身份词查「引文 + URL + 标题 + 页面正文」（宽松）。债券页的引文常常只有 `Yield: 15.58%`，CUSIP 写在 URL 里；原来只查引文会把正确答案全部误杀。
  2. **查询词逐个实测重写**：`CoreWeave 9% 2031 bond`（原查询只搜到 9.75% 那笔）· `AWS segment operating margin` · `Microsoft commercial bookings excluding OpenAI` · `PJM base residual auction results` · `EIA-860M capacity additions`。查询超过约 7 个词会被 DDG 202，已有回归测试钉住。
  3. **identity terms 补全**：CoreWeave 9% 那笔有 RegS / 144A 两个 CUSIP（`USU2069EAB66` / `US21873SAC26`），原来只认一个；拒绝词补上 `21873SAG3`。
  4. **抓正文改为总是抓前 3 条 + 关键词窗口裁剪**：原判据「摘要里有数字就不抓」是错的（股价数字到处都是），目标表格在正文里；`select_windows` 按 `anchor_terms` 取上下文，挤掉导航垃圾。
- 调度：DDG 后端每次 run 上限放到 8（免费），Tavily 仍是 5（按 credit 计费）；原来 6 个字段固定被截到 5 个，`ex_frontier_order_growth` 永远轮不到。
- **仍为手动**：`pjm_capacity_price`（出清价在 PDF 里）与 `eia_monthly_additions`（数字在 XLSX 里），纯文本抓取拿不到。若要做需引入 PDF/XLSX 解析。
- 测试：服务端 **105 passed**；已部署到阿里云并真实跑通。
- **未提交**：本轮 server 改动（含 README/STATUS）待提交。

## 上一批续接入口（2026-12-09，总览改版 + 本地按钮隐藏）

- **云端服务已在阿里云部署并跑通**（`https://capex.benjaminq.cn`），App 侧同步接入已实现但**未提交**。
- 服务器环境：Ubuntu 24.04、1.6 GB 内存（已加 2 GB swap）、**Caddy 2.11**（不是 Nginx，`cio.benjaminq.cn` 是既有站点）、Docker 29.10 + Compose v5.8。
- 部署路径 `/opt/pfa-capex/server`，`.env` 权限 0600，token 明文在 `/root/capex-tokens.txt`（0600，仅 SHA-256 进 `.env`）。
- **Phase 1 结果**：11 个自动指标全部成功，`status: ok`。**FRED 从阿里云完全可达**（本机超时是本地网络问题）。
- **Phase 2 已实现并部署**：DuckDuckGo 搜索 + DeepSeek 抽取 + 四层判读。
  - 搜索后端可切换：`CAPEX_SEARCH_BACKEND` = `ddg`（默认，免注册免卡）/ `tavily` / `disabled`。
  - 新模块：`sources/ddg.py`、`sources/tavily.py`（保留）、`ai/deepseek.py`、`ai/extract.py`、`ai/layers.py`、`pipeline/plan.py`、`pipeline/search.py`。
  - 新表：`evidence`、`search_state`；`/status` 增加配额与能力字段；CLI 增加 `plan` 子命令。
  - **实测踩到的坑**：完整 Chrome UA 会被 DDG 判成机器人回 202；简短 UA 通过。**查询超过约 7 个词也会 202**，所有查询模板已缩短，并有回归测试钉住。
  - 实测结果：5 次搜索 / 0 错误 / 1 个字段成功（`gev_backlog`）；其余 4 个被**正确拒绝**（CoreWeave 证据混了 9.75% 与 9.0% 两笔债、云利润率无具体数值、EIA 只有 MW 没有 GW、PJM 日期不合法）。这正是设计意图：拿不准就保留旧值。
- **测试**：服务端 `uv run pytest -q` → **93 passed**（配额原子性、伪造 quote、出处与引文同源、9.75% 债拒绝、越界/NaN/非 https/未来日期、layers 限制、DDG 解析与限流、日期宽容解析）。
- **App 同步接入**：`CapexMethod.REMOTE`、`CapexSnapshotRemote`、`CapexRemoteMapper`、`pullRemote()`、同步设置 UI、3 语言字符串。App 侧 753 单测全绿，**待真机验收**。

## 上一批续接入口（2026-12-08，云端同步接入 App）

- **App 同步接入已实现，未提交、未出 APK**（等真机验收）。云端服务 Phase 1 已提交（`e22c17a`），但仍未在阿里云部署。
- 领域模型：`CapexMethod.REMOTE`；`CapexMetric` 新增可选 `confidence` / `stale` / `provenance`（[CapexProvenance]），全部有默认值，旧行可直接解码，**无 DB 迁移**（仍 v15）。
- 远端客户端 `data/remote/CapexSnapshotRemote.kt`：强制 https（`allowInsecureForTest` 仅测试用）、Bearer token 只进 header、默认客户端 20s 超时、响应上限 256 KB、ETag/304、状态码映射到 `SnapshotFailure`。
- 映射 `data/capex/CapexRemoteMapper.kt`：未知 code / 非有限值 / 空 unit·asOf·source / 服务端误发 `manual` / 非 https provenance 一律丢弃并记录；layers 复用 `CapexAiParser` 的限制独立校验，不合法整块丢弃（保留本地旧 layers），metrics 与 layers 互不牵连。
- 合并 `CapexRepositoryImpl.pullRemote()`（同一 `lock` 内）：本地 `manual` 永远优先 → 远端覆盖其他 code → 远端缺失保留旧值 → layers/aiModel/aiUpdatedAt 仅在远端 `ai.updatedAt` 严格更新时替换；`generatedAt` watermark 防重复；`undoLatest` 会清 watermark/ETag。
- 设置存储 `CapexSettingsStore`：`serverUrl`/watermark/`lastSyncAt` 走 DataStore；**token 走 `AiSecretStore`（id `capex_sync`）加密存储**，不进 DataStore、不进备份。
- UI：顶栏新增同步按钮（`CloudDownload`）；设置弹窗新增服务器地址 + 掩码 token（可切换显示）+ 保存/立即同步 + 上次同步时间；`REMOTE` 徽标显示「云端」；页面打开且距上次同步 > 6h 自动拉一次。
- 测试：`CapexSnapshotRemoteTest` 13、`CapexRemoteMapperTest` 11、`CapexRepositoryImplTest` 20（含 manual 优先 / keep-last-good / layers 新旧 / watermark / undo 清 watermark / 非 https / 新 schema 拒绝）。
- 待真机验证：配置 URL+token → 同步 → 200 落库；再点一次 304 无新行；错 token 401 中文提示；服务端停 → 旧快照不变；本地手动值跨同步保留；撤销后可重新拉。
- 下一步：真机验收后提交；阿里云部署 Phase 1；Phase 2 Tavily + DeepSeek。

## 上一批续接入口（2026-12-08，AI 资本开支云端服务 Phase 1）

- 用户的云服务计划已审核通过：`C:\Users\dque\.claude\plans\cosmic-mixing-twilight.md`。决策：独立 FastAPI + Docker、官方源 + Tavily + DeepSeek、每日轻量搜索、云端定时 + App 拉取、用户执行部署。
- **Phase 1 服务端已实现，未部署**：新增 `server/`（Python 3.12 / FastAPI / SQLite WAL）。
  - 确定性源：FRED（DGS10/BAA10Y/HY/IG，4 条并发）、腾讯美股（CRWV/ORCL/HYG/OBDC/ARCC）、OpenRouter（付费模型中位价 + 数量）。
  - 快照：`snapshots`/`evidence`/`runs`/`usage_daily`/`search_cache` 表；keep-last-good + stale + warnings；`SnapshotDoc` 与 App code/单位契约一致。
  - API：`/api/capex/v1/snapshots/latest`（Bearer + ETag/304）、history、status、admin refresh、`/healthz` `/readyz`；单 worker 限流。
  - 调度/运维：APScheduler 07:00 Asia/Shanghai、flock + `job_key` 幂等、CLI `doctor` / `run --now --dry-run` / `backup`、Dockerfile/compose、Nginx/Caddy、backup 脚本、README runbook。
- **测试**：`cd server && uv run pytest -q` → **11 passed**（契约、FRED/Tencent/OpenRouter 解析、keep-last-good/stale、Bearer/ETag/304/query-token 拒绝）。
- **真实 smoke**：`doctor` 中腾讯/OpenRouter 可达；FRED 在本机 ReadTimeout（4 条已并发，最坏 20s）；`run --now --dry-run` 生成 partial 快照（5 个价格 + token 两个指标，FRED 4 项标 missing）。这是预期的单源降级；需在 Aliyun 上再跑 `doctor` 验证 FRED。
- **未做**：Tavily + DeepSeek 抽取（Phase 2）；App 的 `pullRemote`/同步 UI（按计划等 App v1 真机验收后再改，避免两批混在工作区）；Docker 未在本机运行（本机无 Docker），部署由用户执行。
- 部署前置：安装 Docker；`.env` 填 `CAPEX_APP_TOKEN_SHA256`/`CAPEX_ADMIN_TOKEN_SHA256`；Nginx 子域名 + 证书；大陆 ECS 先验证 Tavily 可达性（Phase 2 前）。
- **已提交（2026-12-08，本地 3 个提交，未 push）**：`25f2aa3` 配色 A → `5363cd8` 红线修复 → `e22c17a` AI 资本开支 v1 + 服务端 Phase 1。App v1 真机验收已通过。
- 下一步：① 用户在阿里云按 `server/README.md` 部署 Phase 1；② App 同步接入（`CapexMethod.REMOTE`、`pullRemote`）；③ Phase 2 Tavily + DeepSeek。

## 上一批续接入口（2026-12-07，AI 资本开支 v1 实现）

- v1 已实现：独立「AI 资本开支」页 + 总览入口 + 自动行情 + 手动快照 + DeepSeek 判读 + 撤销/预览。**已真机验收，于 2026-12-08 提交（`e22c17a`）。**
- **DB v15**：新增单表 `capex_snapshots`（id / createdAt / asOfEpochDay / method / payloadJson / model / summary，createdAt 索引），`MIGRATION_14_15` 只建表 + 索引；`DatabaseMigrations.ALL` 已注册；`15.json` 已导出并加入 `.gitignore` 白名单。快照用 JSON 存指标/四层判读，避免 v1 就拆多表。
- **自动源**：`CapexRemote` 抓腾讯美股（CRWV/ORCL/HYG/OBDC/ARCC）+ OpenRouter `/api/v1/models`（付费模型混合价中位数、模型数）；`CapexRepositoryImpl` 复用 `MacroSeriesRemote.fetchFred` 抓 FRED DGS10/BAA10Y/BAMLC0A0HYM2/BAMLC0A0CM。行情写入既有 `market_series_points`（`capex_*` seriesCode），无额外迁移。
- **AI 更新**：复用「AI 资产报告」的 DeepSeek 档案（baseUrl/model/protocol/key）；应用先抓数、计算数值，再让模型输出严格 JSON 四层判读；`CapexAiParser` 校验四层、长度、warnings；失败/非法 JSON/来源不完整一律不写快照，旧快照保留。**只把自动行情发给模型，手动录入值不发送**；key 只进 Authorization。
- **手动/撤销/预览**：底部录入面板写 6 个手动字段（云利润率、剔除头部实验室订单增速、CoreWeave YTM、PJM 容量价、GEV backlog、EIA 月度装机）；手动快照保留最新自动值与 AI 判读；`capex_settings` DataStore 的「更新前先预览」默认关，预览态 `applyPending` 才落库；撤销删除最新快照。
- **UI**：`ui/screens/capex/`（Screen/ViewModel/EntryCard/Format），`MarketTheme` + `GlassCard`；总览 `CapexEntryCard`；路由 `capex`；字符串 74 个 key × 默认/简中/港繁（`values-en` 缺失时回退默认英文）。
- **测试**：**715 个单测全绿**（699 + 16：解析/校验/编解码/格式化/仓库失败语义与“手动值不进 prompt”/14→15 迁移）；`:app:compileDebugAndroidTestKotlin` 通过。
- APK：`apk/RICHWIN-AI资本开支-20261207.apk`（92,274,130 字节；SHA-256 `5992127063b41939643e19eed349b1612ee4c06480629fc9df561c8de9da2b79`）。
- 待真机验证：总览入口、首次刷新（FRED/腾讯/OpenRouter 网络）、DeepSeek AI 更新、失败保留旧快照、手动录入、撤销、预览开关、深色/浅色。
- 已知 v1 边界：SEC 分部 / EIA / PDF / 电话会抽取留 v2；10Y 折线只画 3 年；预览显示四层判读摘要，不做逐指标 diff；AUTO 刷新保留上次 AI 判读，重跑 AI 才刷新判读。数据库未 destructive fallback。

## 上一批续接入口（2026-12-07，AI 快照集成可行性）

- 用户新需求：把「查询 AI capex 快照」集成进 APK；用户提供 key；点击更新后应用去查询并按结果更新；失败则不更新；同时保留手动输入。
- 结论：**可做**，但采用「**应用抓公开源 + LLM 只做抽取/归纳**」，不依赖模型网页搜索。原因：现有 `OpenAiCompatRemote` 只支持 Chat Completions / Responses 的 messages/instructions，不含 provider 的 web_search 工具；标准 OpenAI 兼容接口不会浏览网页；付费/登录源（Bondsupermart/TRACE）模型也拿不到。
- 可复用：`AiSettingsStore` + `AiSecretStore`（key 已 AES/GCM 加密、绝不进 prompt/备份/日志）；`AiProfile` 的 baseUrl/model/protocol；`OpenAiCompatRemote.complete()` 做一次性 JSON 抽取；baseUrl 已强制 https。
- 设计要点：
  - 应用先确定性抓 FRED / 腾讯 / OpenRouter / SEC XBRL / EIA 等公开数据；数值类由应用自己算，LLM 不得改写。
  - LLM 只输出严格 JSON（缺失=null + sourceUrl + quote），用于电话会/PDF/公告等非结构化文本；JSON 校验 + 区间校验 + 来源域名校验。
  - 更新走 staging：抓取 → 解析 → 校验 → 预览 diff → 单事务提交；任一步失败保留上一份成功快照，不写半成品。
  - 手动输入与 AI 共用快照存储，method=AUTO/AI/MANUAL；AI 不覆盖手动值，半自动字段默认进「待确认」。
  - 新增 `capex_snapshots` + `capex_metric_values`（或等价快照表），DB v15；只新增表。
  - UI：`刷新行情`（自动）与 `AI 更新快照`分开；失败显示「本次未更新，保留 12-02 快照」；设置页复用 AI 档案。
- 用户已定（2026-12-07）：① key 用 **DeepSeek**，直接复用「AI 资产报告」已配置的 AI 档案（设置 → AI 档案），不新增 key 入口；② **默认一键更新 + 可撤销最近一次**，「更新前先预览」作为设置项（默认关）；③ 其余按建议：自动行情可单独刷新，AI/半自动部分全有或全无；v1 = 自动源（FRED/腾讯/OpenRouter）+ 手动快照表单 + AI 更新框架 + DB v15，v2 = SEC/EIA/PDF/电话会抽取，v3 = 可选 web_search。
- 设计稿 `design/ai-capex-mockup.html` 已补 **④「AI 更新快照」**：使用的 AI 档案（DeepSeek · deepseek-chat）、五步流程（抓取 → 应用计算 → DeepSeek 归纳 → 校验 → 单事务提交）、变更摘要 + 撤销、失败态（保留旧快照 + 重试/只刷新行情）、预览设置说明。
- **仍未改 App 代码**，等用户 review 设计稿 ① ~ ④ 后开始 v1 实现。

## 上一批续接入口（2026-12-05，AI 资本开支设计稿 review）

- 用户新需求：四个 AI 资本开支指标——企业级 AI 商业化、长端美债与算力信用、单位 Token 成本与能效、美国并网与独立供电。
- 已完成可行性分析：四项都能做，但**不能全自动**。硬约束：FRED 的 `BAMLH0A0HYM2` / `BAMLC0A0CM` 都只有 2023-12 起 795 条（ICE 授权），长历史只能用 `BAA10Y`；SEC 分部数据在 10-Q 的 XBRL 实例里，需要按公司维护 segment 映射；LBNL 被 Cloudflare 挡；FINRA TRACE / Bondsupermart 不可自动；OpenRouter 定价 API 可用，但调用量份额 / Artificial Analysis / MLPerf 需手动或半自动。
- 来源清单：`design/ai-capex-sources.md`（新增，未提交）。逐项列出手动/半自动字段、官方入口、更新频率、能否自动获取，以及「我能帮到哪一步」。关键约束：CoreWeave 有 9.0% 与 9.75% 两笔 2031 年债，YTM 不能混用；PJM/ERCOT 要区分实际出清与模拟/申请与获批；LBNL/TRACE/Bondsupermart 不适合 App 直连。
- 设计稿：`design/ai-capex-mockup.html`（新增，未提交）。含总览四卡（商业化 / 融资 / Token / 电力）+ 「算力融资阀门」详情样例（真实 FRED + 腾讯价格双轴图）+ ③「录入与确认」面板（手动快照表单 / 半自动待确认，来源可「打开 ↗」）；自动/半自动/手动标注、数据口径表与 v1 批次建议；加 `?theme=dark` 可直接看深色。
- 输入模型：**刷新只更新自动/半自动**，不会覆盖手动值。半自动（SEC 分部 / EIA）解析成功后进入「待确认」，用户确认或修正后才入库；手动数据走「数据快照」表单，字段为指标 / 数值 / 单位 / 截至日期 / 来源 / 备注，保存为新快照并保留历史。
- 存储影响：手动快照需要新增一张表（metricCode / value / unit / asOf / source / note / updatedAt），对应 **DB v15 迁移**；只新增表，不改已有表。若坚持零迁移，只能先用 app 文件存 JSON，但历史查询/备份/来源字段会更差，不推荐。
- 设计选择（待用户 review）：独立「AI 资本开支」页；四层不合成单一分数；详情样例先做融资阀门；v1 先自动层（FRED + 腾讯 + OpenRouter），第 2 批 SEC 分部 + EIA，第 3 批手动快照。
- 实测数据（2026-12-02/03）：10Y 5.07%（1Y 90%）、Baa−10Y 1.55%（1Y 28%）、HY OAS 3.48%（1Y 96%，仅 3 年）、IG OAS 0.94%（1Y 96%，仅 3 年）；CRWV 52.68、ORCL 105.65、HYG 76.24、OBDC 10.74、ARCC 18.90；OpenRouter 当前 468 个模型有公开定价。
- **本轮只出设计稿，未改 App 代码**。等用户 review 方向后，再按批次实现；如需改详情样例、入口位置或指标清单再调整。
- 工作区现状：资产配色 A 已实现（`Color.kt` / `SemanticColors.kt` / 测试 / APK 已出，待真机验收，未提交）；`OverviewScreen.kt` 红线修复仍未提交；两个设计稿均未跟踪。

## 上一批续接入口（2026-12-04，资产配色 A 落地）

- 用户选定 **A「矿物光谱」**，已落地浅色 + 深色两套分类色与自定义组合色。
- 改动：
  - `Color.kt`：Cat1–Cat9 + CustomCombo 换为 A 浅色值；注释改为「矿物光谱」。
  - `SemanticColors.kt`：深色变体换为 A 深色值（同色相提亮）；注释同步。
  - `SemanticColorsTest`：新增 `categoryColorsKeepChartContrastOnPaper`（9 类 + 自定义组合对暖纸页面底 / 炭纸卡片底均 ≥3:1）；HSL 明度函数改名；浅色常量测试名去掉 “Legacy”。
- 测试：**699 个单元测试全绿**（698 + 1 对比度回归）。
- APK：`apk/RICHWIN-资产配色A-20261204.apk`（91,602,498 字节；SHA-256 `27659d033199b13e2e6c9db8012f7d46849f9e8a3c13ff5220d284a0537a3e57`）。
- 待真机验证：总览饼图 / 9 层堆叠面积、走势详情多线、资产列表色点、深色模式。**连带影响**：头像底色（Cat1–Cat7）与提醒徽标（cat2 严重 / cat4 警告）会跟着换色；重点看提醒的警告/严重色是否还能接受，若不行下一步拆成独立提醒语义色。
- 工作区未提交；真机认可后再提交。拟提交信息：`feat: 资产分类配色改为矿物光谱 A（暖纸/炭纸双套）`。上一轮红线修复的 `OverviewScreen.kt` 仍单独等验收，拟提交 `fix: 总览净值卡移除顶部红色书脊线`。
- 数据库未动，仍 v14；无迁移。

## 上一批续接入口（2026-12-04，资产分类配色 review）

- 用户反馈：总览「净值走势 / 资产分布」里各类资产的颜色不舒服，要求出**两套新的更美观方案**，**先 review，不要先改代码**。
- 设计稿：`design/asset-palette-two-options.html`（新增，未提交）。含当前色板对照、A/B 各自浅色暖纸 + 深色炭纸的 9 类色板、饼图、9 层堆叠面积、对比度/色差/色盲模拟说明与待确认项。
- **方案 A「矿物光谱」**（推荐用于暖纸，低饱和大地色）：
  - 浅色：房产 `#3F6F8C` / 存款 `#A9653F` / 股票 `#3E4E8F` / 黄金 `#A87A1E` / 国债 `#A34F66` / 区块链 `#237A6D` / 公司股权 `#8A5A86` / 场外基金 `#55682A` / 其他 `#6F747D`；自定义组合 `#C2559B`。
  - 深色：`#8FB6CE` / `#E3A27D` / `#82A0E0` / `#E9C46A` / `#D98FA3` / `#5FC0B0` / `#C49BD0` / `#B5C47A` / `#B7BCC5`；自定义组合 `#E07AB8`。
  - 指标：浅色对比度 3.26–6.63；九色最小 ΔE 17.5（房产/其他）；深色对比度 6.49–10.12，最小 ΔE 14.1（房产/场外基金）。红绿色盲模拟最差 3.1（区块链/其他），存款/基金经调深后升到 7.1。
- **方案 B「现代光谱」**（备选，高饱和、色相拉得更开）：
  - 浅色：`#2A6699` / `#C05E24` / `#5343B8` / `#A97A12` / `#C24F6B` / `#0B7F73` / `#8E438F` / `#3F8544` / `#6E7886`；自定义组合 `#D94FA0`。
  - 深色：`#7FB8E8` / `#F29A6A` / `#9A8BFF` / `#F2CC66` / `#F08AA0` / `#3FD0BE` / `#D07FD4` / `#86D08A` / `#AEB6C2`；自定义组合 `#FF6FC8`。
  - 指标：浅色对比度 3.26–6.23，最小 ΔE 25.9；深色对比度 6.05–10.96，最小 ΔE 23.4；红绿色盲下 B 浅色相对最稳（最差 3.7，区块链/其他），B 深色最差 0.8（区块链/其他）。
- 共同原则：股票不用绿（A 靛蓝 / B 紫蓝），黄金赭/琥珀，国债玫，区块链青，股权紫，基金橄榄/绿，其他灰；**自定义组合用洋红单独区分**。A/B 类别语义映射一致。
- 实现影响（待用户选定后）：只改 `ui/theme/Color.kt` 的 Cat1–Cat9 + `CustomCombo` 与 `SemanticColors.kt` 深色变体；同步 `SemanticColorsTest`。连带影响：`AvatarCircle` 用 Cat1–Cat7 做头像底色；`AlertsScreen` 用 cat4/cat2 表示警告/严重，会跟着变——若不想动提醒色，建议拆成独立语义色。
- **review 阶段未改任何 Kotlin 代码**；用户已选 A，落地记录见上一条。
- 工作区现状：本轮配色改动（`Color.kt` / `SemanticColors.kt` / `SemanticColorsTest.kt` / `STATUS.md` / 设计稿）未提交；上一轮「净值卡红线修复」的 `OverviewScreen.kt` 也未提交，均等真机验收。

## 上一批续接入口（2026-12-04，净值卡红线修复）

- 真机反馈：总览「总资产净值」卡顶部有一条朱红线，看起来像没被墨色盖住。
- 原因：上一批 UI 重设计给 hero 加的 3dp 品牌色「书脊」（暖纸主题下为朱红），不是渲染 bug。
- 修复：移除该 3dp 线，hero 恢复整块墨色；无其他视觉/行为改动。
- 测试：**698 个单元测试全绿**；APK：`apk/RICHWIN-暖纸极光-修复-20261204.apk`（91,602,498 字节；SHA-256 `e845e48ceba472bf8f5d440d6568d32c5a315cb40fd5b28a07f8d4e04ddd415f`）。
- 工作区未提交，等真机验收后单独提交：`fix: 总览净值卡移除顶部红色书脊线`。

## 上一批续接入口（2026-12-04，UI 重设计）

- 承接市场状态批次；按用户选择落地 **「B 暖纸基底 + A 市场/恐慌页；数字用 B；底部导航 B」**。
- 主题与 token：
  - 新增 `AppTheme.PAPER`（暖纸，**默认**；null / 未知 id 回退 PAPER），四套旧主题保留。
  - 新增 `SurfaceTokens`（`PaperLight` / `PaperDark`：页面、卡片、描边、阴影、墨色、导航 dock、纸面层色）与 `MarketTokens`（`AuroraLight` / `AuroraDark`：极光渐变、玻璃卡、层色）。
  - `PersonalFaTheme` 提供 `LocalSurfaceTokens` / `LocalMarketTokens`；`Typography` 改为衬线展示体（display / headline / titleLarge），正文保持无衬线；`MoneyText` 增加 `fontFamily` 参数（默认等宽，hero / 详情主值传 Serif）。
- 组件：
  - `PaperCard`：象牙底 + 1px 暖线 + 大范围软阴影（B 的纸叠感）。
  - `GlassCard`：半透明底 + 1px 高光描边 + 大范围软阴影（A；不使用实时 blur）。
  - `MarketTheme`：市场页嵌套 ColorScheme（深色极光 / 浅色极光）；`MarketBackground`：三段渐变底。
- 页面：
  - 总览：暖纸底、墨色 hero + 朱红书脊、`PaperCard`、衬线净值；市场状态入口卡纸面化。
  - 根：Scaffold / 顶栏取暖纸色；底部导航改为纸面 dock + 朱红下划线（**非悬浮**）。
  - 市场状态 / 宏观详情 / 恐慌总览 / 恐慌详情：嵌套 `MarketTheme`；**浅色模式用浅极光变体，深色模式用 A 的深色极光**；玻璃卡、层色、渐变底；详情主值衬线。
- **重要**：默认主题已改为暖纸；**如果之前手动选过主题，需在 设置 → 主题 → 暖纸 手动切换**，否则会保留旧主题的 colorScheme（表面 token 是暖纸，会出现混搭）。旧四套主题保留，但未逐个适配 PaperCard。
- 其他页面（资产 / 订阅 / 提醒 / 设置）继承暖纸 ColorScheme，但仍是默认 Material Card，未逐个换 `PaperCard`；后续可扫尾。
- 测试：**698 个单元测试全绿**（主题默认断言已改为 PAPER）；APK：`apk/RICHWIN-暖纸极光-20261204.apk`（90,421,174 字节；SHA-256 `41a49350e585556b9036ad5e2460eb55144a441d535ad9dff112381885ab4f82`）。
- 工作区未提交，等真机验收。拟提交信息：`feat: UI 重设计 — 暖纸基底与极光市场页（默认主题暖纸）`。

## 上一批续接入口（2026-12-04，日期标签修复）

- 承接 2026-12-03「市场状态四层仪表盘」批次；本日**修复走势图 X 轴年份未补零**：
  - 现象：长跨度（>400 天）标签用 `year % 100` 但没有补零，2001-09 显示为 `1/09`（应为 `01/09`）。
  - 修复：`FearFormat.axisDay` 的年份、月份统一 `padStart(2, '0')`；短跨度的月/日也补零（`03/05`）。该函数被恐慌指数走势图与宏观走势图共用，两处一并修复。
  - 回归测试：新增 `FearFormatTest`（3 项：2001-09 → `01/09`、2000-01 → `00/01`、短跨度补零、`day()` 仍为 `yyyy-MM-dd`）。
- **698 个单元测试全绿**（695 + 3）；验收 APK：`apk/RICHWIN-市场状态-日期修复-20261204.apk`（91,064,542 字节；SHA-256 `ad9c3cbe964bc971931bb0ce296eeca38e4164409db3a06f8710da8b77f7a7c0`）。
- 工作区仍未提交（市场状态批次 + 本修复一起等真机验收）。拟提交信息：`feat: 市场状态四层仪表盘 — 环境/实体/情绪/趋势与 10 个新指标`；本修复可并入该提交，或单独 `fix: 走势图 X 轴年份补零`。
- 其余数据源、架构、局限与 2026-12-03 条目一致；数据库仍为 v14，无迁移。

## 上一批续接入口（2026-12-03，历史）

- 项目目录：`C:/AIProjects/Claude/PersonalFA-1`，分支 `main`。
- **「市场状态四层仪表盘」批次已实现，695 个单元测试全绿，APK 已产出，工作区未提交，等真机验收后提交。**
  - 验收 APK：`apk/RICHWIN-市场状态-20261203.apk`（91,064,474 字节；SHA-256 `3cbf630ebd2c56c5b58aee64596da93e2b4409870b299718f059dd23213703ba`）。
  - 拟提交信息：`feat: 市场状态四层仪表盘 — 环境/实体/情绪/趋势与 10 个新指标`。
- 功能：
  - 总览页「恐慌指数」入口卡**替换为「市场状态」卡**（四层温度 + 涨跌/状态），点击进入四层仪表盘。
  - 仪表盘：环境（期限利差 / 信用利差 / NFCI）、实体（铜金比 / 粮食篮子 / BTC 哈希率）、情绪（原 6 个恐慌指标 + VIX/VIX3M 期限结构）、趋势（SPX / BTC / 哈希 200 日线偏离，**不打分**，只显示 2/3 位置）。
  - 宏观详情：默认 **5 年**，可选 1 年 / 全部；利差与偏离带零轴和负值染色，粮食带基期 100，VIX 期限带 1.0 参考线；铜金比与粮食展示归一化分项。
  - 情绪行点击进入现有恐慌指数详情；「查看恐慌详情」进入原恐慌总览。
- **数据源修正（重要，必须读）**：设计稿原用高收益债 OAS `BAMLH0A0HYM2`，但 FRED 因 ICE 授权限制**只返回最近 3 年**（约 785 条），无法计算 5 年分位。实现改用 **Baa − 10Y 信用利差 `BAA10Y`（1986 年起，10,228 条）**。因此「环境」真实读数约为 **41 中性**（原设计稿为 64 偏紧）：信用利差偏松、曲线偏平、金融条件中性。`design/market-dashboard-mockup.html` 顶部已加修正横幅，`design/data-sources.md` 末尾有完整数据源表。
- 数据层：**复用 `market_series_points`，DB 仍为 v14，无迁移**。新增 `MacroRawSeries`（10 条原始序列）与 `MacroIndicatorId`（10 个指标）；FRED 走 `cosd` 增量，CBOE 走 `If-Modified-Since` 304，新浪国际期货 JSONP（2016-12 起，无日期参数，每次全量约 250 KB），blockchain.info 哈希率（备源 Coin Metrics）；4 小时新鲜度、失败 1 小时重试、并发合并、单事务写库（本地有数据时只回写最近 30 天）。
- 派生计算全部本地：铜金比、粮食等权篮子（日对数收益累乘，基期 100）、200 日线偏离、同比、midrank 分位；不产生额外网络请求。
- 相对设计稿的简化（已与用户确认范围）：铜金比/粮食的分项用归一化迷你卡展示，未做双轴叠加开关；官方月度食品指数交叉验证未纳入 v1。
- 测试：**641 → 695（+54）全绿**，覆盖新浪/哈希/FRED 解析器、远端（304/备源/超大体/断网）、宏观仓库（新鲜度/增量/部分失败/条件请求）、派生统计（比值/篮子/200DMA/同比/综合分）、仪表盘与详情 ViewModel。
- 文档：`design/data-sources.md` 新增「市场状态四层仪表盘」章节；`design/market-dashboard-mockup.html` 顶部加数据源修正说明。
- 待办：真机验收本批；认可后提交（只 commit 不 push、无署名尾注）。后续可选：官方月度食品指数交叉验证、双轴分项叠加、把宏观指标接入提醒/AI。

## 上一批续接入口（2026-11-25，历史）

- 项目目录：`C:/AIProjects/Claude/PersonalFA-1`，分支 `main`。
- **「恐慌指数 / 市场情绪」批次已全部实现，641 个单元测试全绿，APK 已产出，工作区未提交，等用户真机验收后提交。**
  - 验收 APK：`apk/RICHWIN-恐慌指数-20261125.apk`（90,040,862 字节；SHA-256 `f7daf014d9df834866636bbb459715ccf507349d24e45c968fb745b545ea674f`）。
  - 拟提交信息：`feat: 恐慌指数 — 六个市场情绪指数与价格相关性走势（DB v14）`。
- 功能范围：总览页新增「恐慌指数」入口卡（综合温度 + VIX/VXN/加密 F&G 迷你走势）→ 恐慌指数总览页（6 个指数，按股市/加密/商品分组）→ 单指数详情页（近 1/5 年/全历史分位、双轴走势、区间统计、解读）。
  - 指数：VIX、VXN、VVIX、GVZ、OVX（CBOE）+ 加密恐惧贪婪（alternative.me）。
  - **详情页区间：默认 1 年，可选 1M/3M/6M/1Y/2Y/3Y/全部**（用户明确要求补 2 年、3 年）。
  - **价格叠加（用户明确要求）**：详情页右轴叠加相关价格（VIX→标普500、VXN→纳指100、VVIX→VIX、GVZ→GLD、OVX→USO、加密 F&G→比特币），默认开启、可关；并给出区间内**日对数收益**的相关系数与强弱/正负描述。
- 数据层：
  - 新表 `market_series_points`（主键 `seriesCode + epochDay`），**DB v13→14**，`MIGRATION_13_14` 只建新表；`DatabaseMigrations.ALL` 统一注册，`DatabaseModule` 与测试共用，避免漏注册。`app/schemas/.../14.json` 已导出并加入 `.gitignore` 白名单。既有 `DatabaseMigrationTest` 改为 12→13→14 链，新增 `DatabaseMigration13To14Test`（用提交的 13.json 建真实 v13 文件库、每表 2 行中文数据，迁移后逐列比对 + 新表可写 + 重开不丢）；`SqlCipherMigrationTest`（instrumentation）同步到 v14，仅编译未执行（无设备）。
  - 远端 `DefaultMarketSeriesRemote`：CBOE CSV（**304 条件请求**）、alternative.me（limit 增量）、腾讯日 K（起始日 + 条数，**单次上限 2000**，GLD/USO 须用 `usGLD.AM`/`usUSO.AM`）、FRED CSV（cosd 增量）；备源：CBOE→FRED（VVIX 无 FRED）、BTC FRED→OKX（最近 300 天）。响应体上限 4MB。全部为公开 GET，无任何用户数据；缓存不进备份。
  - 仓库 `MarketSentimentRepositoryImpl`：4 小时新鲜度窗口 + 失败 1 小时重试间隔；完全无缓存时必重试；并发调用合并为同一 Deferred（应用级作用域，离开页面不中断）；单事务批量写库；**本地已有数据时只回写最近 30 天**（CBOE 每次返回全量，避免每日重写近万行）；失败源持久化到 `app_meta`。
  - 统计纯函数 `FearIndexStats`：midrank 分位（整数并列不偏高）、分位/均值/中位数、波动率五档评级、F&G 固定五档（0–25/26–46/47–54/55–75/76–100，按实测数据边界）、综合温度、日对数收益 Pearson、等距抽样。
- UI：`ui/screens/sentiment/`（入口卡、总览页、详情页、ViewModel×2、Canvas 双轴图、分位轨道、五档刻度、迷你走势）。走势图**只拦截水平拖动**，竖向滑动交给页面滚动；触摸显示十字准线 + 指数/叠加值气泡；日期统一 `yyyy-MM-dd`。万得恐惧色为独立语义（红=恐慌、绿=平静，与红涨绿跌无关），已并入 `SemanticColors` 深浅两套。
- i18n：112 个新 key × 4 套（`values` / `values-en` / `values-zh-rCN` / `values-zh-rHK`），已删除 3 个未使用 key。英文默认回退不变。
- 测试：**575 → 641（+66）全绿**，覆盖解析器（两种 CBOE 列格式、坏行/非正值/NaN、同日去重、F&G 边界、腾讯 day/qfqday、OKX）、远端（304、If-Modified-Since、主备切换、增量参数、超大体拒绝、断网）、仓库（新鲜度跳过、强制刷新、增量写入、部分失败、并发合并、修订窗口）、统计（分位/分位窗口/评级/综合/相关/抽样）、构建器与 ViewModel（默认 1 年、2/3 年、叠加开关、未知 id）、v13→14 迁移。
- 说明：本批原计划的独立审查子代理超时未产出结论，已由我逐项自审（并发/写库/迁移/解析/手势/文案），修正 3 处（手势抢占、日期格式、未使用资源）。
- **工具链路径已变更**：`PersonalFA/.toolchain` 已不存在，现在用**本仓库** `C:/AIProjects/Claude/PersonalFA-1/.toolchain/env.sh`（已在 `.gitignore`）。
- 数据源细节（含实测的体积/上限/字段位置）见 `design/data-sources.md` 末尾新增章节；UI 设计稿 `design/fear-index-mockup.html`（浅/深双模预览）。
- 待办：真机验收本批；若认可再提交（只 commit 不 push、无署名尾注）。后续可选：把恐慌指数接入提醒规则、AI 报告引用情绪数据（需先评估隐私口径）。

## 上一批续接入口（2026-09-14，历史）

- 项目目录：`C:/AIProjects/Claude/PersonalFA-1`。
- 当前分支：`main`。**与 origin/main 同步（本地领先 0 个提交）**——用户已自行推送全部提交（`git rev-list --count origin/main..main` = 0，远端另出现 Release4/v1.1.0/v1.2.0/v1.3.0 等 tags）。
- **「P7 深色模式细化」批次含两 bug 返工，全部完成实现，待用户真机验收后提交**（工作区未提交，等用户认可）：
  - 语义色深色变体：新增 `ui/theme/SemanticColors.kt`（`data class SemanticColors(gain/loss/cat1-9/customCombo)` + `LocalSemanticColors` staticCompositionLocal + `semanticColorsFor(darkTheme)` 双态解析）。**浅色套复用 Color.kt 既有常量（零视觉回归）**，深色套为提亮变体。接入点：概览饼图/堆叠面积图（`colorFor(category, semantic)`）、走势详情、资产明细、提醒（涨跌色改 `semantic.gain/loss`）。
  - 深浅模式三档开关：`ThemeStore` 增 `darkMode: Flow<String?>`（null=跟随系统 remove-key 模式，"light"/"dark" 强制）；MainActivity `when(darkMode)` 计算 darkTheme 传 `PersonalFaTheme`；设置页「外观」组新增「深浅模式」行 + 三选一对话框（跟随系统/浅色/深色，当前项徽章）。常量在 MainActivity（private companion）与 SettingsScreen（internal const）各一份。i18n 四目录齐备（dark_mode_light/dark_mode_follow_system 等）。
  - **真机验收返工（2026-09-14 修复两个深色 bug，其中 logo 方案二次返工）**：① 走势详情页 X/Y 轴刻度数字深色不可见——`MultiSeriesTrendChart.kt` 的 `rememberStartAxis`/`rememberBottomAxis` 显式传 `label = textComponent(color = MaterialTheme.colorScheme.onSurfaceVariant, textSize = 12.sp)`（显式传入的 axis 不继承 `ProvideChartStyle(m3ChartStyle())` 的 M3 轴样式，之前用 Vico 默认深色字；十字准线气泡标签白字黑底本就双模式可见，其局部变量改名 `crosshairAxisLabel` 避免与新轴标签重名）。② 顶栏「盈睿伴」logo 深色不可见——PNG 图片不随主题变色。**第一版 `-night` 资源限定符方案被真机反馈否定**（`-night` 按 Activity Configuration 的 uiMode 解析、只跟系统深浅，App 内「深色」强制档不改变 uiMode 故不选中）。改为代码选图：night 变体挪至非限定目录命名 `logo_title_night.png`（`drawable/`、`drawable-zh-rCN/`、`drawable-zh-rHK/` 各一张，PIL 生成：暗色文字→白字（不透明度=原暗度，保抗锯齿）、亮背景→全透明），`AppTheme.kt` 新增 `LocalDarkTheme`（staticCompositionLocal，PersonalFaTheme 内 provides darkTheme，含强制档），`PersonalFaRoot.kt` 顶栏按 `LocalDarkTheme.current` 选 `logo_title_night`/`logo_title`。对系统深色与 App 强制深色档均生效，无 Activity 重建。
  - 测试：新增 `SemanticColorsTest`（4 项：深浅两套不同、浅色=旧常量、深色更亮、九分类色两两不同）+ `SettingsViewModelDarkModeTest`（3 项：档位读取/强制写入/切回 null 清键，Fakes-over-Mocks + Robolectric 内存 Room + FixedKeyProvider 替身）+ `FakeThemeStore`。**完整构建成功，575 tests / 0 failures / 0 errors / 0 skipped**（568 → 净增 7；bug 返工不新增测试）。
  - 验收 APK：`apk/RICHWIN-深色模式修复2-20260914.apk`（89,594,218 字节，logo 修复二次返工版；`apk/RICHWIN-深色模式修复-20260914.apk` 为被否定的 `-night` 限定符版本，仅留档）。拟提交信息：`feat: 深色模式细化——语义色深色变体与深浅模式三档开关`（含两 bug 修复及 logo 修复二次返工）。
- 数据库仍为 v13，本批零 schema 改动（darkMode 存 DataStore）。destructive fallback 保持移除；不要未经重新验证恢复数据库预打开逻辑（曾在用户手机闪退）。
- Key 存储层说明：`AiSecretStore` 接口在 `d78098e`/`9635053` 两提交间按 profileId 形态演进（工作区连续开发），`d78098e` 单独 checkout 不能编译属已知取舍，最终树=验证过的树。
- 隐私硬约束不变：API Key 永不进 prompt/备份/日志；外发字段仅白名单。
- 用户电脑无法 USB 调试；本地无 emulator。不把提供 USB 日志作为继续工作的前提。
- 下次先读本文件并检查 `git status` / 当前分支。P7 后续批次（无障碍/性能/E2E/发布签名）尚未排期。继续遵守分批交付、真机认可后提交、只 commit 不 push。
- 本机构建仍使用下文 portable 工具链；不读取真实密钥、财务数据库或忽略的探针配置文件。

## 最新验收（2026-09-08）

- 用户确认 `apk/RICHWIN-启动时序排查-20260908.apk` 可正常进入登录界面，随后明确反馈「验证都通过了，旧数据可以迁徙成功」。该 APK 作为本批已验收版本。
- 保留旧版启动时序，不重新引入数据库预打开及对应 UI 门禁；保留正式 12→13 无损迁移和禁止 destructive fallback。
- 本地完整构建通过，492 项测试全部通过；用户实际升级和功能验证通过。用户未提供旧库版本号，因此不据此扩大已证明的迁移支持范围；SQLCipher instrumentation 仍仅编译、未执行。
- 撤去新增启动流程后真机恢复正常，但未取得原闪退堆栈，具体底层异常仍未确定。以下排查记录中的「待验证」为当时状态，以本节最新验收为准。

## 本批实现与排查记录：数据库 12→13 无损迁移（2026-09-08）

### 启动时序排查包（2026-09-08，尚未定位真机根因）

- 用户反馈迁移包及 Provider 启动保护修复包均闪退，卸载后全新安装仍闪退；此前 AI 流式 APK 正常。此前故障注入仅证明保护边界漏洞，不能当作用户闪退根因。
- 本次单变量诊断：`RootViewModel.kt` 与 `AppRoot.kt` 恢复 HEAD 原启动时序，撤去数据库预打开和不可用状态 UI 门禁；保留 `DatabaseModule.addMigrations(12→13)`、禁止 destructive fallback 和 schema 基线。未知版本仍拒绝打开并保留文件，但本诊断包不再有根页面失败提示保护，可能闪退。
- 移除随门禁废弃的 helper/故障注入测试；保留并调整真实 DataStore + 实际生成 Factory 会话测试，验证 Loading→LoggedOut→LoggedIn→LoggedOut。迁移文件库测试及 SQLCipher instrumentation 保留。
- 排查证据：预打开版本真实 Room+DataStore+Factory 空库成功路径已通过；编译 lambda 返回值正常转换为 Unit；新旧 APK 的 12 个 native 库全部逐字节一致，DEX 无重复类。未得到设备异常堆栈，未确认根因，无真实回归 RED→修复 GREEN 证据。
- 曾运行真实 PersonalFaApp/MainActivity 的 Robolectric 挂载 smoke 测试并通过，但未断言最终页面状态，可能停留 Loading 或 DatabaseUnavailable，不能证明登录 UI 或真实 SQLCipher 正常；该弱断言临时测试已移除。
- 本次完整离线构建 `:app:assembleDebug testDebugUnitTest :app:assembleDebugAndroidTest` 成功（2m36s），**492 tests / 0 failures / 0 errors / 0 skipped**；未测覆盖率。code-reviewer 只读审查无 CRITICAL/HIGH 问题，仍需设备验证。
- 诊断 APK 已另存 `apk/RICHWIN-启动时序排查-20260908.apk`，不覆盖之前两个 APK；SHA-256：`7bdfca552d7aa01949be8aa56f0d545e0e0309d2522873712dfd35c3fda281ee`。无设备、无模拟器，不下载镜像，不读真实 DB/密钥，不提交、不推送。以下启动保护及测试计数为历史批次记录，不代表当前诊断代码。

### 历史排查：启动保护修复（已被上述诊断改动替换）

- 已复现保护边界漏洞：原 `RootViewModel` 直接注入 `AppDatabase`，实际 KSP 生成 Factory 在 ViewModel 构造前调用数据库 provider；合成 `IllegalStateException` 因而逃逸，无法显示保留数据提示。同一 Factory 回归测试修复前 1 项失败，改为 `Provider<AppDatabase>` 后通过；数据库构造及打开均位于 IO 和启动异常保护范围内。
- 另以 `UnsatisfiedLinkError` 复现原 `catch(Exception)` 未覆盖的原生链接失败（5 项中 1 项失败），限定补充 `catch(LinkageError)`；取消仍重抛，新增测试确认 `OutOfMemoryError` 不被吞掉。没有使用 `catch(Throwable)`。
- 本地完整构建 `:app:assembleDebug testDebugUnitTest :app:assembleDebugAndroidTest --offline` 成功，**497 tests / 0 failures / 0 errors / 0 skipped**。主工作区实际 diff 经 code-reviewer 只读复审，无 CRITICAL/HIGH 问题；未测量覆盖率。
- 核对本地 SQLCipher 4.6.1 runtime 字节码，未发现 factory 口令置零或预打开后 helper 二次访问失效的证据。启动直接依赖未发现 SyncManager 提前构造数据库路径。
- portable SDK 未安装 emulator/system-images，也无本地 AVD；未下载系统镜像。**上述故障注入证明保护漏洞，尚未证明用户手机闪退的实际异常；真实 SQLCipher 仪器测试、旧 APK 覆盖升级及提示 UI 仍待设备验证。**
- 修复 APK 使用新文件名 `apk/RICHWIN-数据库启动保护修复-20260908.apk`，保留原迁移 APK。未清用户数据、未读取真实密钥、未恢复 destructive fallback、未提交或推送。


- 仅支持有可靠历史来源的 **12→13**；移除 destructive fallback，未知升级/降级拒绝打开并保留数据库。未实现或宣称完整 6→13，不伪造 v10。
- `DatabaseMigrations.MIGRATION_12_13` 仅新增 AI 历史表及其复合索引；不改密钥及既有业务 schema。KSP schema 参数已移到顶层 `ksp { arg(...) }`，当前 v13 开启导出。
- 历史 v12 fixture 从 git `395072d` 的实际 8 张实体表及 AppDatabase 重建；已核对该目录与 `0999ccc^` 相同。测试源位于 `app/src/test/java/com/yingjing/pfa/data/local/historical/`，仅改包名、数据库类名、移除 DAO accessor、开启 schema 导出。不是从当前库删 AI 表冒充历史，也不是原发布 APK 中提取的数据库。
- 版本化 schema：`app/schemas/com.yingjing.pfa.data.local.AppDatabase/13.json` 和 `app/schemas/com.yingjing.pfa.data.local.historical.HistoricalV12Database/12.json`。两者由当前 Room 编译器生成；历史 JSON 的来源是上述历史实体重建，非当年已导出文件。`.gitignore` 仅对这两份文件开放。
- 新增 3 项 Robolectric 文件库测试：8 张表各 2 行合成数据逐列保留、旧索引与新 AI 索引、AI DAO 写入及再次打开；合成未知版本 11/14 拒绝升级/降级且保留原文件版本和哨兵数据（不是对 v11 历史 schema 的证明）。另新增 3 项启动门禁测试，覆盖预打开顺序、失败不订阅会话、取消重抛。
- RootViewModel 在 IO 线程预打开数据库，失败显示中/英/繁保留数据提示，不挂载登录/业务页 DAO collector，不显示原始异常，不提供清库操作。Application / AppLockManager 启动只读 DataStore；后台 SyncManager 和 BackupWorker 维持既有失败结果/retry 处理，未扩展密钥恢复。
- 实际验证：portable 工具链后台执行 `:app:assembleDebug testDebugUnitTest :app:assembleDebugAndroidTest` 成功；JUnit XML 合计 **494 tests / 0 failures / 0 errors / 0 skipped**。未配置/测量覆盖率百分比。
- 新增 SQLCipher instrumentation 测试：从历史 schema 建加密 v12 合成库，同一测试口令迁移及再次打开、验证哨兵和 AI 表写入。测试 APK 已编译，ZIP 确认含历史 12.json 与当前 13.json；历史资产随版本化文件交付，不要求先跑 kspTest。
- `adb devices -l` 无设备，因此 **SQLCipher instrumentation 未运行，真实旧 APK 覆盖升级及失败提示真机 UI 未验证**。测试不读取真实数据库或 secrets。
- 交付 APK：`apk/RICHWIN-数据库无损迁移-20260908.apk`。用户真机验证认可后才提交；本批不提交、不推送。


## 一句话现状
个人金融资产管理 Android App，P0–P6 + 新股(IPO) + 净值走势详情(含自定义组合) + 资产页分组增强(含折叠状态保留) + 负债自动还款 + 设置中心 + 房产指数自动估算 + 多语言国际化(中/英/繁) + 实物金/其他/场外基金三类资产 + 场外基金净值在线抓取 + 加密主备容灾(CoinGecko→OKX 备路) + 应用锁(切回重新认证) + AI 助手（资产报告 + 持仓分析：Responses 双协议 / 历史记录 / Markdown 渲染增强 / 备份纳入 / SSE 流式实时输出 / 多配置档案·Key 加密入库 / 报告语气档 / 截断检测+max_tokens 档案设置） + 设置页隐私宣言 + 订阅管理（底部第 5 Tab）+ 国际财经快讯提醒 + 提醒删除 + 房产估算提示改进（数据库 12→13 无损迁移完成）+ **P7 深色模式细化（已提交）** + **恐慌指数（已提交）** + **市场状态四层仪表盘（环境/实体/情绪/趋势 + 10 个新指标，DB 仍 v14，待真机验收）**，**UI 重设计（暖纸基底 + 极光市场页，默认主题暖纸，待真机验收）**，**698 个单元测试全绿**，最新 debug APK 已产出（`apk/RICHWIN-暖纸极光-修复-20261204.apk`，红线修复版）。此前各批提交已由用户全部推送，本地与 origin/main 同步；当前市场状态批次在工作区待验收提交。

## 本机构建（关键：无系统级 JDK/SDK，用仓库外 portable 工具链）
```bash
source /c/AIProjects/Claude/PersonalFA-1/.toolchain/env.sh   # 载入 JDK17/AndroidSDK/Gradle
cd /c/AIProjects/Claude/PersonalFA-1
./gradlew :app:assembleDebug testDebugUnitTest --console=plain
```
- **联网操作（下载依赖/首次构建/curl 探接口）必须关闭沙箱**（Bash `dangerouslyDisableSandbox: true`），否则网络被拦（退出码 137）。
- `.toolchain/`、`build/`、`local.properties`、`*.apk`、`.claude/settings.local.json` 均已在 `.gitignore`。
- APK 产物：`app/build/outputs/apk/debug/app-debug.apk`；手动复制到 `apk/RICHWIN-<功能>-<yyyymmdd>.apk` 交用户真机验证。
- **长构建（assembleDebug+test 正常约 2–5 分钟，冷启动 Daemon 约 10 分钟）建议走后台**（Bash `run_in_background: true`，轮询读输出文件）——前台撞上 10 分钟超时被 kill 会残留 gradle test 进程、锁住 `build/test-results/.../output.bin`，导致下次构建卡十几分钟并因文件锁 `IOException` 失败。遇此：`./gradlew --stop` + `rm -rf app/build/test-results` 后重构即恢复。
- 测试结果统计：解析 `app/build/test-results/testDebugUnitTest/TEST-*.xml` 的 tests/skipped/failures/errors 属性（当前 575 个全绿）。

## 技术栈 / 结构
Kotlin2.0 · Compose(Material3) · Hilt · Room+SQLCipher(整库加密) · WorkManager · OkHttp+kotlinx.serialization · 图表 Canvas 自绘。
分层：`ui`(Compose+ViewModel) / `domain`(model+usecase+repository接口) / `data`(local Room + remote + repository实现 + sync + backup)。minSdk 29 / target 35。

## 已完成（对照原始需求 a–e）
- a. 全类别资产 CRUD：房产/存款/A股/港股/美股/账户现金/黄金ETF/国债ETF/公司股权/区块链/负债 ✅
- b. 多币种 ¥/HK$/US$ 切换 ✅
- c. 每日自动取价 + 净值 + 走势线图 + 分布饼图（+ 走势详情子页：日/月/年、多选类别、缩放、横屏、万元）✅
- d. 提醒：新股(东财申购日历)/持仓到期/持仓波动/市场指数/**国际财经快讯(RSS 主备双源+关键词打分)** + 提醒删除（滑动/多选/全部） ✅
- e. 免费接口 + 省流量：新浪/腾讯行情、CoinGecko、新浪汇率、东财新股；每日一次批量 ✅
- 多用户 · 本地加密库 · 生物识别 · 加密备份/恢复 + 每周自动备份 ✅
- 资产页展示：类目/子类目**两级折叠** · 股票分 6 市场子类目（美股/美股现金/A股/A股现金/港股/港股现金；账户现金按币种自动归类，无 DB 改动）· 组内按默认币种**换算后市值降序** · 每类**背景色**区分（与走势图同色）✅
- 负债自动还款：可设**每月还款本金 + 每月还款日**（留空=每月最后一天）；每日同步时按上次扣款年月**补扣所有错过月份**、从欠款本金扣减、**扣到 0 结清**，自动重算净值（逻辑在纯函数 `LiabilityRepayment`）✅
- 设置中心：①顶部 ⚙️ 入口 · 个人资料（昵称/性别/年龄）· 默认货币切换 · 改用户名（查重）/改密码（旧密码校验）✅　②首字母头像 · 指纹登录开关（DataStore，控制登录页指纹按钮）✅　③行情/备份「周期(天) + 整点时间」可配、启动 KEEP 变更 REPLACE、提醒跟随行情（`ScheduleTime` 纯函数算首次延迟；WorkManager 尽力而为，非精确闹钟）✅
- UI 优化：顶栏 `CenterAlignedTopAppBar`「设置(左上) · 标题居中 · 立即刷新(右上，含 Snackbar)」（`RootViewModel`）；资产页股票 6 子分类标题各显示合计金额（`PortfolioSubGroup.totalText`）✅
- 资产页折叠状态保留：一级分类 + 股票二级子类目的展开/折叠状态**跨页面切换保留**。进程级 `@Singleton PortfolioCollapseStore`（`StateFlow<Set<String>>`，集合中存在=展开）；初始空集→**首次进入资产页全折叠**，用户展开过的加入集合，再次进入恢复上次状态。不落盘，冷启动回全折叠。`PortfolioViewModel` 注入并暴露 toggle，`PortfolioScreen` 改为消费 `expandedCategories`/`expandedSubGroups`（正向 expanded 语义）。✅
- 房产按 70 城二手住宅指数自动估算：用户可为房产开启「按 70 城二手住宅价格指数自动估算」，App 每月抓取指数、以录入值为基准累乘环比因子得估算现值，反映到净值/快照/资产页。全程本地、零服务器。数据源东方财富 `datacenter-web`（`RPT_ECONOMY_HOUSE_PRICE`，`SECOND_HOUSE_SEQUENTIAL` 二手环比，filter 一次多城，带 6 天新鲜度跳过）。**不 mutate manualValue**（基准始终是录入值）；估算值存新字段 `estimatedValue`（sync 派生写回，与 `currentPrice` 同构）；`valueBaseDateEpochMs` 记录基准月；纯函数 `RealEstateEstimator.estimate()` 累乘 `secondSequential/100`。表单「所在城市」改 70 城可搜索下拉；详情页展示估算值/基准/累计调整。新增 `HousePriceRemote/Parser/Repository/Dao/Entity/Cities/Estimator`。✅
- 净值走势「自定义组合」走势线：除总净值与各类资产独立走势外，新增「自定义组合」——用户多选若干资产类别，系统按日合计其总值显示为一条线。复用现有每日分类快照 `category_snapshots`，**无需改 DB、立即有完整历史**。`TrendSeriesBuilder` 纯函数扩展：新增 `TREND_CUSTOM_ID="CUSTOM"` + 可选参数 `customCategories`，对该 id 把多类别同 epochDay 的 amount 求和（缺失类别按 0 不贡献）；`TrendDetailScreen` 加「自定义组合」chip，勾选后 `AnimatedVisibility` 展开二级多选器（已选 chip 可点取消、「+ 类别」下拉追加、「全选/清空」快捷），**排除负债**（负值混入合计会误导）。新增主题色 `CustomCombo`（紫红 #8E24AA）。✅
- **多语言国际化（i18n）**：新增 `StringResolver`/`AppLanguage`/`LanguageStore`，per-app locale 经 `AppCompatActivity` + `LocaleListCompat` 应用（跟随系统或手动切换：简中/繁中/英文）。资产类型/币种/市场指数/导航项/时间粒度显示文案全部键化（`displayName`→`displayRes`）；校验文案与渲染解耦（`ValidationFailure` 取代裸 `String`）。默认 `values/strings.xml` 改英文回退，新增 `values-en`/`values-zh-rCN`/`values-zh-rHK`。主题 parent 改 `Theme.AppCompat.DayNight.NoActionBar`，新增 `appcompat` 依赖。✅
- **设置页拆分**：`SettingsScreen` 重构为分组卡片 + 语言选择对话框；新增 `ProfileEdit`/`SyncDetail`/`BackupDetail` 子页（二级页共享 `SettingsViewModel`）；支持切换语言、清理历史快照。✅
- **金额统一格式化**：新增 `MoneyText`（等宽字体对齐）+ `MoneyFormat` 多重载（带币种符号），概览/走势详情/资产明细/饼图统一接入。✅
- **资产类型扩展**：新增 `PHYSICAL_GOLD`（实物金，新浪 `hf_XAU` 现货价按盎司/克换算）、`MISC`（其他，带 `note` 备注）、`OTC_FUND`（场外基金，带子分类）。`Holding`/`HoldingEntity`/`AppDatabase`(v9→11) 同步加字段，备份导入导出贯通。✅
- **场外基金净值在线抓取**：新增 `FundQuoteRemote` + 东方财富 `fundgz` JSONP 实现（`FundNavParser`：`gsz`/`dwjz` 字符串接收、`toDoubleOrNull` 容错，优先估算净值回退官方净值）。`QuoteRepositoryImpl` 仅对 `autoFetchNav=true` 的「中国大陆」持仓在线抓取净值写回；「其他」子分类保持手录。表单提供「中国大陆/其他」筛选标签（切换时清空手录净值）；统计页两类合并显示，仅详情页区分。✅
- **历史快照清理 + 备份汇率**：`SnapshotRepository.deleteBefore` + DAO `deleteOlderThan` 支持清理旧快照；`FxRepository.save` + 备份导出/导入汇率；`UserRepository.observeUser` 用于恢复后币种符号刷新。✅
- **加密主备容灾**：CoinGecko `/simple/price` 为加密货币主数据源，新增 OKX 备路（`OkxRemote` + `OkxParser` + `OkxCoinMap`），CoinGecko 失败/空时自动回退到 OKX `/api/v5/market/index-tickers`，`FallbackCryptoRemote` 串联两源取首个有效结果。✅
- **应用锁（切回重新认证）**：应用从后台切回前台（`ProcessLifecycleOwner` 的 ON_STOP）或冷启动时，在当前页之上盖一层锁定遮罩，需密码或指纹解锁后回到之前正在看的页面，不丢失浏览位置与导航状态（类似银行/支付宝）。新增 `AppLockManager`（`@Singleton`，进程级 `isLocked` 真相源）、`AppLockViewModel`（密码解锁复用 `UserRepository.login` PBKDF2 校验，指纹解锁调 `unlockByBiometric`）、`LockScreen` Composable。设置页「账号与安全」分组加「应用锁」开关（`SyncStateStore.appLockEnabled`，默认启用）；关闭后切回不锁。新增 `lifecycle-process` 依赖 + `@ApplicationScope` CoroutineScope（`AppCoroutineModule`）。冷启动无闪烁：`isLocked` 初始 true，`AppRoot` 的 `sessionState` 初始 Loading 显示空 `Box`。✅
- **AI 助手（资产报告 + 持仓分析）**：OpenAI 兼容**双协议**（Chat Completions / Responses），服务商预设 DeepSeek/OpenAI/Kimi/Qwen/腾讯混元/豆包/自定义（选中回填默认 baseUrl/model，可手改；豆包 model 需填方舟模型 ID 或接入点 ep-xxx）。实现要点：
  - 基建：`AiSecretStore`（Keystore AES/GCM，alias `pfa_ai_key`、文件 `ai_key.bin`，仿 DatabaseKeyProvider）+ `AiSettingsStore`（DataStore "ai_settings"，key 只进 SecretStore；protocol id 存字符串，`AiApiProtocol.fromId` 反查未知回退 CHAT_COMPLETIONS）+ `AiChatParser`（Chat Completions 解 choices[0].message.content；Responses 解 output_text/output 数组，errorBody **优先中文 message_zh**）+ `OpenAiCompatRemote`（双协议路径 `/chat/completions` vs `/responses`；`@AiClient` OkHttp，connect 15s/read 120s/callTimeout 180s；逐状态码显式映射 401/429/5xx，CancellationException rethrow）+ `PortfolioPayloadBuilder`（脱敏白名单：只发 category/type/name/currency/quantity/cost/price/value/plPct 等；**绝不外发 userId/username/note/时间戳**；20k 字符预算超限降级为分类汇总）+ `AiPromptBuilder`（报告模板 7 节 / 分析模板 6 节，双语，禁表格禁代码围栏，规则引导关键数字加粗）+ `AiAssistant`（串 session→holdings→fx→snapshot 趋势→payload→prompt→complete，按协议出请求）。
  - 设置页：`settings_ai` 二级页（`AiSettingsViewModel` 独立，key 明文不进 state 只有尾号掩码；https 校验；**协议选择**（FlowRow 双 chip）；测试连接；**错误详情直显**服务商原始 message）。
  - 报告页：`ai_report`（Idle/Loading/Done/Error 四态 + 隐私同意对话框 + SAF 导出 Markdown `CreateDocument("text/markdown")`）+ `AiMarkdownText` 轻量渲染（H1-H3/Bullet/Numbered/Quote/**表格**/段落合并，`####`+ 降级剥净 `#`，行内 `**加粗**`）+ Overview 入口卡。
  - 分析页：`ai_insight`（同骨架 + 可选追问输入，无导出）+ Overview 双卡入口。
  - **历史记录**：生成成功自动保存 `ai_report_records`（命名「报告/分析 yyyy-MM-dd」），`ai_report`/`ai_insight` 页内底部「历史」区按日期从新到旧列出，可点回看、左滑/按钮删除（带确认对话框）。DB v12→13（破坏性迁移）。VM `flatMapLatest` 订阅历史流；删除经 pendingDelete 确认 + deletedHint Snackbar。
  - **SSE 流式实时输出（2026-09-08）**：报告/分析生成改为边到边渲染，不再等全文。`AiRemote.stream()`（SSE 逐行 `readUtf8Line`，`invokeOnCompletion{call.cancel()}` 支持取消中止阻塞读，`flowOn(IO)`）→ `AiStreamEvent`（Delta/Model/Completed/Failed）→ `AiAssistant.reportStream()/insightStream()` → VM `Generating` 渐进更新 markdown → `AiMarkdownText` 实时渲染 + **自动跟随滚动**（距底 <200dp 才跟随，手动上滑回看不抢滚动）。`AiChatParser.parseSseData`：Chat 协议取 `delta.content`（**过滤 `reasoning_content` 思考过程**），Responses 协议按 `type` 分派（`*.done` 收尾事件带全文**不重复追加**），流内 error 事件转 BAD_REQUEST 中文提示；单条 data 行 TCP 截断→JSON 容错跳过；`[DONE]` 哨兵忽略；空正文流→EMPTY_RESPONSE。错误映射与一次性补全一致（401/429/5xx/超时/网络断）。AI 设置页「测试连接」仍走 complete() 不变。
  - **备份纳入**：`BackupData` 增 `aiRecords`（全量导出导入）+ `aiSettings`（provider/baseUrl/model/protocol/includeDetails/consented）；**API Key 明确不进备份**（Keystore 换机恢复失效，新机重录）——测试断言备份明文不含 key。老备份无新字段→空列表/null 不覆盖本机（向后兼容）。恢复后 consented 随行免重复隐私弹窗。
  - 隐私硬约束：API Key 只进 Authorization 头不进 prompt；报告内容不落盘不进日志（无 logging interceptor）；导出走 SAF 由用户自选位置。
- **订阅管理（底部第 5 Tab）**：三批实现（数据层 DB v12 → UI 三件套 → 测试+构建）。
  - 数据层：`SubscriptionEntity`/`SubscriptionDao`（DB v11→12 破坏性迁移）+ `Subscription`/`SubscriptionCategory`(VIDEO/MUSIC/AI/SOFTWARE/CLOUD/NEWS/OTHER)/`BillingCycle`(WEEKLY/MONTHLY/QUARTERLY/YEARLY，`monthlyFactor` 折算) + `SubscriptionRepository`/Impl；续费顺延纯函数 `SubscriptionRenewal`（月末钳制锚定顺延结果不漂移，如 1/31→2/28 后续停在 28；跨年多周期一次顺延到第一个未来日期，不重复计费）；成本汇总纯函数 `SubscriptionCost`（inactive 剔除、按展示币种换算、byCategory 降序 0 排除）。
  - UI 三件套：`SubscriptionScreen`（汇总卡月均+年化 + 筛选 ALL/ACTIVE/INACTIVE + 即将续费 Top3 + 全部列表）→ `SubscriptionFormScreen`（新建/编辑，周期/币种/提醒提前天数，保存前校验金额>0/日期合法；停用开关）→ 详情入口复用编辑页。
  - 行内币种语义：**行内金额按订阅自身计费币种展示（不换汇）**；仅汇总卡换算到用户默认展示币种（修复「USD 订阅显示 ¥」错配；`SubscriptionViewModel` 经 `flatMapLatest` 对 defaultCurrency 响应式刷新）。
  - 备份兼容：`BackupData`/`BackupManager` 增订阅表导出导入；到期提醒复用 `AlertRules`。
  - 品牌图：`drawable/logo_title.png`（+zh-rCN/zh-rHK 语言限定变体），`PersonalFaRoot` 顶栏展示。

## 数据源关键事实（详见 design/data-sources.md）
- 新浪行情 `hq.sinajs.cn`：需 `Referer: https://finance.sina.com.cn` + **GBK 解码**；现价字段位：A股/ETF 第3、港股第6、美股第1；汇率第8。
- 指数：沪深300 `sh000300`、恒生 `rt_hkHSI`、标普 `gb_$inx`。
- CoinGecko `/simple/price` 目前免费直连可用（未来可能需免费 Demo Key）。
- 新股：东财 `datacenter-web.eastmoney.com/api/data/v1/get?reportName=RPTA_APP_IPOAPPLY`（注意报表名会变）。
- 房产：手动估值 + **已实现按 70 城二手住宅价格指数自动估算**（东方财富 `datacenter-web`，`RPT_ECONOMY_HOUSE_PRICE`，`SECOND_HOUSE_SEQUENTIAL` 二手环比，filter 多城批量请求，pageSize=500；带 6 天新鲜度缓存到 `HousePriceIndexEntity`）。表单「所在城市」70 城可搜索下拉，开启估算后 sync 派生 `estimatedValue`。

## 注意事项
- **DB 当前 version = 13**（v12 订阅表，v13 AI 历史记录表）；本批移除 `fallbackToDestructiveMigration`，仅注册已验证基线 12→13；不支持的版本拒绝打开并保留数据，详见顶部未提交批次。
- 订阅续费日展示走 `SubscriptionRenewal.displayRenewal`（只读顺延，不动库），真实推进在每日 sync 的 `advance`。
- 分类走势历史从 v6 起每日累积；当天仅 1 点显示「数据积累中」。
- 资产页「账户现金」按币种映射到股票子类目：¥→A股现金、HK$→港股现金、US$→美股现金（纯展示归类，录入仍为「账户现金」+ 选币种；组织逻辑在 `PortfolioSectionsBuilder`）。
- 净值走势「自定义组合」：选中 CUSTOM 但未勾任何类别时，该序列全 null（时间轴靠 totals 提供），图上不显示线——属正常空态。
- **多语言**：默认 `values/strings.xml` 为英文回退，未设 locale 的设备显示英文；中文落在 `values-zh-rCN`/`values-zh-rHK`。旧 OTC 持仓无 `autoFetchNav` 字段→视为手录，需手动补标为「中国大陆」才走在线抓取。
- **场外基金净值端点**：东方财富 `https://fundgz.1234567.com.cn/js/{code}.js` 的 `gsz`/`dwjz` 字段语义、https 可达性须在设备上联网验证；项目未配 `network_security_config.xml`，已统一用 https 适配默认禁明文。
- **应用锁**：每次从后台切回都锁（不区分停留时长，最高安全性）。锁定遮罩仅出现在 `LoggedIn` 态；未登录/冷启动无 `current_user_id` 时 `AppRoot` 走 `LoggedOut`→`AuthScreen`，遮罩 collector 把 `isLocked` 重置为 false。指纹解锁不重新校验密码——设备指纹=已登录身份凭证。关闭「应用锁」开关后，切回不锁、冷启动也不锁。

## 待办（可选，用户未定优先级）
1. ~~房产按国家统计局 70 城房价指数自动估算涨跌~~ ✅ 已完成。
2. ~~国际财经提醒~~ ✅ 已完成（2026-09-09，RSS 主备双源 + NewsScorer 关键词打分）。
3. P7 打磨：深色模式细化、无障碍、性能、E2E、发布签名；数据库当前仅支持 12→13，更早版本须先取得可靠历史证据再评估支持范围。
4. ~~根目录 `settings.json` 含 `ANTHROPIC_AUTH_TOKEN` 等密钥，未入 `.gitignore`~~ ✅ 已补进 `.gitignore`（`settings-ds/glm/xzprj.json` + 预览 html），均未入库。
5. **AI 流式输出已上线**（2026-09-08）；若后续再探 SSE 接口，探针脚本（`probe_*.py`，已被 gitignore）与输出 txt（**未被 gitignore**，用完即删，勿入库）放在仓库根目录，用完即删。

## git
- 分支 `main` 含全部；特性分支按 `feature/*` 开发后 `--no-ff` 合并。
- 提交信息用中文 `<type>: <desc>`，**不加署名尾注**（用户全局禁用 attribution）。
- **上一批四项改动已本地提交**（截至 2026-09-01，主分支 `main`）：
  - `5c0d87d` feat: 应用锁 — 切回应用需重新认证（密码/指纹）
  - `0c98e05` refactor: 资产分类配色调整为浅色调九色色相错开
  - `403995d` feat: 房价指数同步反馈明示 — 同步弹窗展示「已更新至 X 月 / 已是最新」
  - `645eddd` feat: 加密货币主备容灾 — CoinGecko 主路失败自动回退 OKX 备路
  - 更早：`4336816`（4 套高端配色+改名 RICHWIN）/ `ffb84bb`（三主题配色）
  - `.gitignore` 已收紧为 `settings-*.json` / `*-preview.html` 通配，覆盖所有根目录密钥文件与预览产物（均未入库）。
- **AI 助手 + 订阅管理已一并本地提交（2026-09-03，主分支 `main`）**，未推送。含订阅管理三批、AI 助手四批、行内币种修复、品牌 logo 资源。
- **2026-09-04 五项改动分 5 个 commit 本地提交（主分支 `main`，未推送）**：
  - `b945ad1` feat: OpenAI Responses 双协议支持（TokenHub hy3）+ 设置页协议切换与错误详情直显
  - `0999ccc` feat: AI 历史记录自动保存/列表/删除 + 备份纳入 AI 记录与设置（API Key 除外）
  - `c81bbdd` feat: AI 报告 Markdown 渲染增强（表格/粗体/引用）+ 提示词引导关键数字加粗
  - `4d9dc96` fix: 趋势明细页类别按最新一天金额从大到小排序
  - `6be7fa2` chore: gitignore 增加本机探针脚本（testhunyuan.py / probe_*.py）
- **2026-09-07 两项改动本地提交（主分支 `main`，未推送）**：
  - `c7b52b1` feat: AI 历史记录条目可点击打开浏览 — 回放该次生成内容（报告页回放后可导出）
  - `be76745` docs: 项目根新增 CLAUDE.md — 固化协作节奏/构建方式/隐私与密钥约束
  - 471 个单元测试全绿；APK：`apk/RICHWIN-历史记录点击查看-20260904.apk`
- **2026-09-08 AI 流式实时输出本地提交（主分支 `main`，未推送）**：
  - `fdf356c` feat: AI 报告/分析改为 SSE 流式实时输出 — 生成中逐段渲染+自动跟随滚动
  - 488 个单元测试全绿；APK：`apk/RICHWIN-AI流式输出-20260907.apk`（用户已真机验证通过）
- **2026-09-10 四项改动分 3+1 个 commit 本地提交（主分支 `main`，未推送）**：
  - `c2f2a03` feat: 国际财经快讯提醒（含提醒删除 UI，混合批次按文件级归属合并提交）
  - `d78098e` feat: AI API Key 加密入库 — Keystore 文件方案改为数据库键值表存储
  - `9635053` feat: AI 助手多配置档案 — 每服务商一档+多自定义档案，Key 按档案独立加密存储
  - 541 个单元测试全绿；APK：`apk/RICHWIN-AI多配置-20260910.apk`（用户已真机五场景验证通过）
- **2026-09-10 房产估算 + AI 语气档两项改动本地提交（主分支 `main`，未推送）**：
  - `fc79cbc` fix: 房产估算提示改进 — 详情页占位文案明确化、表单城市收紧 70 城、指数最新月独立展示
  - `a208cb6` feat: AI 报告语气档（分析师/伙伴）与设置页隐私宣言
  - 552 个单元测试全绿；APK：`apk/RICHWIN-AI语气与隐私宣言-20260910.apk`（用户已认可提交）
- **2026-09-11 两项改动已本地提交并由用户推送**：
  - `d2c76b9` fix: 房产表单城市下拉展示 70 城全量 — 去掉 take(20) 无声截断
  - `a8e57a7` feat: AI 截断检测与输出上限档案设置 — SSE 保留 finish_reason=length 信号，max_tokens 随档案持久化（568 测试全绿；APK：`apk/RICHWIN-AI截断检测与上限-20260911.apk`，用户已认可）
- **2026-09-11 P7 深色模式细化（语义色深色变体 + 深浅三档开关）+ 2026-09-14 两 bug 返工（轴刻度色/logo night 资源）已完成实现，工作区待真机验收后提交**：575 tests 全绿；APK：`apk/RICHWIN-深色模式修复-20260914.apk`。
- **用户自行 push**：提交链不代推，用户自己推送（当前已全部推送，本地与 origin/main 同步）。
