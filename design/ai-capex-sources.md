# AI 资本开支 · 手动/半自动数据来源清单

> 用途：给「AI 资本开支」页的「数据快照」表单提供来源、字段与频率。
> 原则：**能公开结构化获取的自动拉；需要登录/付费/人工判断的，只做来源链接 + 手动快照，不抓取、不伪装成实时。**
> 最后核对：2026-12-06。

## 一、企业 AI 商业化（季度）

| 要记录的字段 | 去哪里找 | 怎么找 | 自动化 |
|---|---|---|---|
| 云分部收入 / 营业利润 / 利润率 | SEC EDGAR 10-Q/10-K；公司 IR | 10-Q 的 segment note；XBRL 实例里的 `StatementBusinessSegmentsAxis` | 半自动：解析 XBRL 后确认 |
| RPO / backlog / 商业订单增速 | 10-Q/10-K、8-K、财报电话会 | 搜索 `remaining performance obligations`、`backlog`、`commercial bookings` | 手动 |
| 剔除头部实验室的订单增速 | 财报电话会 Q&A | 搜索 `excluding OpenAI`、`non-frontier`、`enterprise`、`run rate`；只记管理层明确披露的口径 | 手动 |
| AI 业务年化运行率 | 财报电话会 / 8-K | 搜索 `annual run rate`、`AI revenue` | 手动 |
| 资本开支 / 数据中心租赁承诺 | 10-Q/10-K 现金流与承诺附注 | `purchases of property and equipment`、`operating lease`、`commitments` | 半自动/手动 |

**来源**

- SEC EDGAR 全文检索：<https://efts.sec.gov/LATEST/search-index?q=%22excluding%20OpenAI%22>
- SEC 公司文件：<https://www.sec.gov/edgar/searchedgar/companysearch>
- Microsoft IR：<https://www.microsoft.com/en-us/investor>
- Amazon IR：<https://ir.aboutamazon.com>
- Alphabet IR：<https://abc.xyz/investor>
- Oracle IR：<https://investor.oracle.com>
- 免费电话会纪要（Motley Fool）：<https://www.fool.com/earnings-call-transcripts/>
  - 例：MSFT Q1 2027 <https://www.fool.com/earnings/call-transcripts/2026/10/29/microsoft-msft-q1-2027-earnings-call-transcript/>
- 付费/需登录（可选，不自动抓）：Seeking Alpha、Quartr、Bloomberg。

**注意**

- “剔除头部实验室”不是标准财务指标；管理层没披露就记「未披露」，不要估算。
- 云分部口径各公司不同（Azure、AWS、Google Cloud、OCI），字段表里要带公司 + 分部 + 财季。
- 10-Q 的 segment 数据在 XBRL 实例里，不在 `companyfacts` 聚合接口；需要按公司维护 member 映射。

## 二、长端美债与算力信用（周）

| 要记录的字段 | 去哪里找 | 怎么找 | 自动化 |
|---|---|---|---|
| 10Y 美债 | FRED `DGS10` | CSV/图表 | 自动 |
| Baa−10Y 信用利差 | FRED `BAA10Y` | CSV/图表 | 自动 |
| 高收益 OAS | FRED `BAMLH0A0HYM2` | **仅最近 3 年**（ICE 授权） | 自动，标注 3Y |
| 投资级 OAS | FRED `BAMLC0A0CM` | **仅最近 3 年**（ICE 授权） | 自动，标注 3Y |
| CoreWeave 个券 YTM | FINRA TRACE / Bondsupermart / Deutsche Börse / 财经媒体 | 见下；记录债券代码、期限、价格、YTM、日期 | 手动 |
| CDS 5Y | 机构报价 / 财经媒体 | 没有免费公开 API；只记录媒体口径 + 日期 | 手动 |
| 股价与相对走势 | 腾讯美股 / Stooq | CRWV、ORCL、HYG、OBDC、ARCC | 自动 |

**来源**

- FRED：<https://fred.stlouisfed.org/series/DGS10>、<https://fred.stlouisfed.org/series/BAA10Y>、<https://fred.stlouisfed.org/series/BAMLH0A0HYM2>、<https://fred.stlouisfed.org/series/BAMLC0A0CM>
- FINRA 固定收益查询：<https://www.finra.org/finra-data/fixed-income/bond>
- Bondsupermart 债券页（9.0% 2031，Reg S，CUSIP `USU2069EAB66`）：<https://www.bondsupermart.com/bsm/bond-factsheet/USU2069EAB66>
- Bondsupermart 文章（收益率破 15%）：<https://www.bondsupermart.com/bsm/article-detail/coreweave-bond-yields-top-15-sector-headwinds-trigger-a-sell-off-should-sell-or-hold-RSS494>
- Deutsche Börse 债券页（9.0% 25/31）：<https://live.deutsche-boerse.com/bond/usu2069eab66-coreweave-inc-9-25-31>
- CoreWeave IR（9.75% 2031 定价）：<https://investors.coreweave.com/news/news-details/2026/CoreWeave-Announces-Pricing-of-1000-million-of-9-750-Senior-Notes-due-2031/default.aspx>
- Yahoo/Tradeweb 报道（17.91% YTM、74.23 美分）：<https://finance.yahoo.com/technology/ai/articles/coreweave-bonds-plunge-2031-yield-160749981.html>

**注意**

- **CoreWeave 有两笔 2031 年债：9.0% 与 9.75%。** 不能把两笔的 YTM 混成一个数；快照里必须带 `债券代码/CUSIP + 票息 + 到期日`。
- Bondsupermart 在 App 直连会 403；FINRA TRACE 可能需要接受协议/登录；Deutsche Börse 页面可公开看，但报价可能延迟。
- CDS 没有免费公开源；不要把“新闻里的 CDS 区间”当成实时报价。
- 高收益/投资级 OAS 的 3 年窗口要显示在卡片上，不能算 5 年分位。

## 三、Token 成本与能效（月）

| 要记录的字段 | 去哪里找 | 怎么找 | 自动化 |
|---|---|---|---|
| 模型 API 单价 | OpenRouter Models API | `pricing.prompt` / `pricing.completion`，换算 $/1M tokens | 自动 |
| 模型篮子加权价格 | 自建篮子 | 选定模型 + 权重，算 blended $/1M | 自动（篮子定义手动） |
| OpenRouter 调用量/份额 | OpenRouter Rankings | 周榜/月榜；没有稳定公开 API | 手动/半自动 |
| 模型智力/速度/价格前沿 | Artificial Analysis | 页面读取；无公开 API | 手动 |
| 官方定价与涨价/降价 | OpenAI / Anthropic / Google 等定价页 | 记录变更日期与旧/新价格 | 手动 |
| MLPerf 每瓦吞吐 | MLCommons MLPerf Inference / Power | 结果表；半年更新 | 手动/半自动 |
| 长期推理成本衰减 | Epoch AI | 数据集/图表 | 手动 |

**来源**

- OpenRouter Models API：<https://openrouter.ai/api/v1/models>
- OpenRouter Rankings：<https://openrouter.ai/rankings>
- Artificial Analysis：<https://artificialanalysis.ai>
- MLCommons MLPerf Inference：<https://mlcommons.org/benchmarks/inference-datacenter/>
- MLCommons MLPerf Power：<https://mlcommons.org/benchmarks/power/>
- Epoch AI Data：<https://epoch.ai/data>
- 官方定价页示例：<https://openai.com/api/pricing/>、<https://www.anthropic.com/pricing>、<https://ai.google.dev/pricing>

**注意**

- 模型篮子要固定版本/权重；否则“价格下降”可能只是换了更便宜的模型。
- OpenRouter 的模型价格是路由挂牌价，不等于所有云厂商的实际合同价；卡片上要写“OpenRouter 挂牌”。
- Artificial Analysis 的“智力评分”是第三方口径，不能当官方 benchmark。

## 四、并网与独立供电（月/季）

| 要记录的字段 | 去哪里找 | 怎么找 | 自动化 |
|---|---|---|---|
| 月度新增装机（气/核/储） | EIA-860M | 下载 XLSX，按燃料汇总 | 半自动（解析 XLSX） |
| 并网队列/等待年限/撤回率 | LBNL Queued Up | 年度 Excel/报告；页面有 Cloudflare | 手动 |
| PJM 容量拍卖出清价 | PJM RPM / BRA report | 记录 delivery year、$/MW-day、procured MW、缺口 | 手动 |
| ERCOT 大型负荷并网 | ERCOT Large Load Integration / TAC report | 记录新增 LLI 数、MW、获批/通电 MW | 手动 |
| FERC 直连数据中心裁决 | FERC eLibrary | 记录 docket、裁决、日期 | 手动 |
| GEV/BE/CEG/VRT/ETN backlog/lead time | 公司 IR / 8-K / 10-Q | 记录 backlog、book-to-bill、交付排期 | 手动 |

**来源**

- EIA-860M：<https://www.eia.gov/electricity/data/eia860m/>
- LBNL Queued Up：<https://emp.lbl.gov/queues>
- PJM RPM：<https://www.pjm.com/markets-and-operations/rpm>
- PJM 2028/29 BRA 报告：<https://www.pjm.com/-/media/DotCom/markets-ops/rpm/rpm-auction-info/2028-2029/2028-2029-bra-results-report.pdf>
- ERCOT Large Load Integration：<https://www.ercot.com/services/rq/large-load-integration>
- ERCOT March TAC 报告：<https://www.ercot.com/files/docs/2026/03/12/March-TAC-Report.pdf>
- FERC eLibrary：<https://elibrary.ferc.gov>
- GEV IR：<https://www.gevernova.com/investors>
- Bloom Energy IR：<https://investor.bloomenergy.com>
- Constellation IR：<https://www.constellationenergy.com/investors>
- Vertiv IR：<https://investors.vertiv.com>
- Eaton IR：<https://www.eaton.com/us/en-us/company/investor-relations.html>

**注意**

- PJM 2028/29 BRA 的 headline 是 **$325/MW-day（UCAP）**，另有未封顶模拟价（如 $554.72）不要混用；记录时要写“实际出清/模拟”口径。
- ERCOT 的 queue 数字有“申请/获批/通电”三种状态，不能只记一个总数。
- LBNL 页面 App 直连会被 Cloudflare 挡；按年手动下载或随版本内置。

## 五、建议的更新节奏

| 频率 | 动作 | 预计耗时 |
|---|---|---|
| 每周 | 看 FRED 10Y/Baa、CRWV/ORCL/HYG；CoreWeave 债券 YTM 有变化就填快照 | 5 分钟 |
| 每月 | OpenRouter 价格/调用量、EIA-860M、PJM/ERCOT 有新公告才填 | 15 分钟 |
| 每季度 | 读 4 家云厂 10-Q + 电话会；填云利润率、RPO、剔除头部实验室订单；GEV/BE/VRT backlog | 1 小时 |

## 六、我能帮你做到哪一步

- **能**：公开网页/PDF/Excel/JSON 的检索、下载、解析、汇总；按周/季度给你一份带来源和日期的快照（Markdown/JSON），你 review 后录入 App。
- **不能**：登录你的 Bondsupermart/Seeking Alpha/Quartr 账户；绕过付费墙；提供实时 CDS/TRACE 机构报价；在 App 后台持续自动运行。
- **App 内**：自动源刷新；半自动源“解析 → 待确认”；手动源“来源链接 + 表单 + 历史快照”；到期显示「待更新」，不会静默用过时值。
