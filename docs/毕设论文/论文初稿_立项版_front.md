## 摘 要

生鲜零售这几年被两股力量同时推着走。一边是规模继续扩大，2024 年即时零售规模已达 7810 亿元、同比增长 20.15%，2026 年将突破 1 万亿元；另一边是损耗与信任的老问题始终没有解决：传统流通链条损耗偏高，退货与售后纠纷集中在"实物与描述不符"和"客服不退款、平台不处理"。对中小生鲜商家来说，这些数字落到日常，就是每天扔掉的临期货、说不清的缺斤短两，以及一单一单磨掉的邻里信任。

针对这些痛点，本文拟设计并实现一套面向中小生鲜商家的浏览器/服务器架构电商平台。后端拟基于 Spring Boot 3.2.2 与 MyBatis-Plus，用 MySQL 8.0 做持久化，热点读由进程内缓存组件承载，Redis 作为可选组件承担多实例令牌吊销与定时任务互斥；前端拟采用 Vue 3 组合式 API 与 Element Plus，图表用 ECharts 渲染。系统拟覆盖商品与规格、批次库存与保质期、冷链温控与履约、订单交易、营销促销、会员积分、售后退款、经营分析、系统管理九个业务域，数据库经 E-R 建模规划约 50 张表。

在基础功能之上，本文拟把调研中归纳的行业短板直接做成产品能力：五十元以内、凭证齐全的售后单自动审核自动退款；顾客录入实收重量后缺重差额自动核算原路退回；冷链订单按履约节点绑定温度采样，发货前越温即拦截；履约超时首次判定即主动退配送费并告知。食品安全方向拟落四条工程防线：批次级先到期先出库、供应商资质准入、定时任务分布式锁、冷链数据与订单运单绑定。为让这些能力在并发下仍然成立，订单、退款、库存、积分、秒杀等关键路径拟统一使用带原状态条件的更新与唯一键兜底。质量保障拟按功能、性能、安全三层展开：接口端到端与单元测试分层编排，JMeter 压测真实后端并设吞吐与时延目标，越权、注入与凭证管理等缺陷类纳入对抗性审查；系统边界拟按"建模真实、数据源分级"划清，温度采样与外部承运商等暂缺环节以模拟数据实现并显式标记。

**关键词：** SpringBoot；Vue；生鲜电商；损耗治理；冷链溯源

---

## ABSTRACT

Fresh-food retail has been pushed along by two forces at once. On one side the market keeps expanding: instant retail alone reached 781 billion yuan in 2024, up 20.15 percent year on year, and is expected to pass one trillion yuan in 2026. On the other side, the old problems of shrinkage and trust remain unsolved. Losses stay high along traditional distribution chains, and returns and after-sales disputes concentrate on goods that do not match their description and on refunds that go unanswered. For small and medium-sized fresh-food merchants these numbers translate into produce thrown away every day, short-weight disputes that cannot be settled, and neighbourhood trust eroded one order at a time.

In response to these pain points, this thesis proposes to design and implement a browser–server e-commerce platform for small-to-medium fresh-food merchants. The backend is planned on Spring Boot 3.2.2 with MyBatis-Plus, using MySQL 8.0 for persistence; hot read paths are to be served by an in-process cache component, while Redis serves as an optional component for cross-instance token revocation and scheduled-task mutual exclusion. The frontend is planned with Vue 3's Composition API and Element Plus, rendering charts with ECharts. The system is planned to cover nine business domains — products and specifications, batch inventory and shelf life, cold-chain temperature control and fulfilment, order transactions, marketing promotions, membership points, after-sales refunds, business analytics, and system administration — with roughly 50 tables derived from E-R modelling.

Beyond baseline features, the industry weaknesses identified during research are to be turned directly into product capabilities. Claims under fifty yuan with complete evidence are to be approved and refunded automatically. Once the customer enters the actual weight, any short-weight difference is to be calculated and refunded without human intervention. Every cold-chain order is to bind temperature samples to its fulfilment nodes, and shipments are to be blocked before dispatch if a sample is out of range. The first time a fulfilment delay is detected, the delivery fee is to be refunded proactively and the customer notified in-app. Four engineering defences are planned for food safety: batch-level first-expiry-first-out deduction, supplier qualification gating, a distributed lock for scheduled tasks, and the binding of cold-chain records to orders and waybills. To keep these guarantees under concurrency, order, refund, inventory, points and flash-sale paths are to rely uniformly on state-conditioned updates and unique-key guards. Quality assurance is planned across functional, performance and security tiers: interface end-to-end tests and unit tests arranged in suites, JMeter load tests against the real backend with explicit throughput and latency targets, and adversarial review covering broken access control, injection and credential hygiene. The system boundary is to follow a "real modelling, graded data sources" principle: components whose external counterparts are still missing, such as temperature probes and external carriers, are implemented with simulated data sources that are explicitly tagged.

Key words: SpringBoot; Vue; Fresh E-commerce; Loss Governance; Cold-chain Traceability

---
