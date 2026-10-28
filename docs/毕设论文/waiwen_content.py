# -*- coding: utf-8 -*-
"""外文译文正文内容：Mohan M, Amin S. Green Cold Chain Logistics ... Logistics 2025, 9(3): 112.

块类型：
  ('subtitle'|'author'|'affil'|'abstract'|'h1'|'h2'|'p'|'blank', text)
  ('fig', 文件名片段, 宽度cm, 题注)
  ('figpair', 左文件, 右文件, 左宽, 右宽, 子标签行, 题注)
  ('table', 表号, 题注, 列宽twips, 行数据, 表注)
  ('refshead',) / ('refitem', text) / ('appendixhead',) / ('appendixpage', 序号)
"""

TITLE_CN = "绿色冷链物流：生鲜食品运输冷藏单元的温室气体减排"
TITLE_EN = ("Green Cold Chain Logistics: Minimising Greenhouse Gas Emissions of "
            "Fresh Food Products in Transport Refrigeration Units")
AUTHOR = "曼努·莫汉（Manu Mohan），肖赫尔·阿敏（Shohel Amin）*"
AFFIL = "英国伯明翰阿斯顿大学工程管理系，伯明翰 B4 7ET"

ABSTRACT = (
    "摘要：背景：生鲜食品需求的增长带动了冷链物流（CCL）的广泛应用，而冷链物流因依赖高能耗的运输冷藏单元"
    "（TRU）显著加剧了温室气体（GHG）排放。出于在食品保鲜与环境可持续性之间取得平衡的需要，本文围绕生鲜食品，"
    "探讨降低冷链物流温室气体排放的实用策略。方法：运用定量与定性分析方法，对伦敦交通局与苏格兰交通局的"
    "数据进行分析，评估替代TRU技术与路径优化实践的排放影响。结果：研究发现，电动与低温（液氮）TRU配合改进"
    "的路径规划与运营实践，可显著降低二氧化碳、氮氧化物与颗粒物的排放，表明存在不牺牲食品品质而由产业主导"
    "减排的可行策略。结论：本文建议政府与产业协同发力，支持技术适配与基础设施升级，并加强对冷链物流系统中"
    "实时监测与可再生能源集成的研究。"
)

KEYWORDS = "关键词：绿色冷链物流；运输冷藏单元；温室气体排放；低排放车辆；碳足迹"

INTRO = [
    "由于全球贸易的快速扩张和消费者对生鲜食品需求的提升，运输冷藏单元（TRU）在冷链物流（CCL）中的重要性"
    "显著增加。从农场到餐桌，这些系统对于保障需要特定温度区间、易腐变质的商品的安全与品质至关重要。然而，"
    "这种高能耗的冷链物流带来了显著的环境影响。Wang等[1]指出，冷链物流在食品供应链整体碳排放中占比可观，"
    "凸显了该行业巨大的环境效应。此类物流系统碳足迹的主要驱动因素是运输与制冷需求，二者消耗大量能源并推高"
    "温室气体排放[2,3]。",

    "为应对上述环境问题，有必要探究面向TRU的绿色物流策略的内在依据。在某些情形下，冷链物流的技术约束使更"
    "高能效系统的实施变得困难[4]；在既有基础设施上引入新技术的高昂初始成本，给冷链物流带来显著挑战[5]；"
    "此外，许多地区缺乏一致的法规与标准，使在全球范围内推行可持续实践的努力更加复杂[6]。要解决这些问题并在"
    "冷链物流中实现可持续方案，需要对现有方法进行系统审视[7]。",

    "本文关注全球环境可持续性，以及缓解气候变化影响的迫切需求。物流行业——尤其是冷链物流——对世界经济"
    "至关重要，却又显著贡献了温室气体排放[2]。气候变化的紧迫性，以及高效物流对降低生鲜农产品碳足迹的实质"
    "作用，使该主题成为学者与产业从业者共同关注的重要议题[5]。与此同时，政策制定者、企业领导者和消费者日益"
    "认识到采用可持续物流技术的必要性[8]，这种意识提升为绿色物流方案的采纳营造了有利氛围。除评估现有方法的"
    "利弊之外，本文还识别了行业温室气体排放的根本构成要素，并探索可应用于实际场景的新方法。",

    "本文回答一个研究问题：如何通过现实运营层面的改变与技术适配，在不损害食品品质的前提下有效降低冷链物流"
    "的温室气体排放？围绕这一问题，本文识别冷链物流中温室气体排放的主要贡献源，评估低排放TRU技术与物流策略"
    "的有效性，并针对城市与乡村两类场景提出实用的、情境化的减排方案。本文采用混合方法案例研究路径，使用来自"
    "伦敦交通局与苏格兰交通局的数据，以代表不同的地理与监管情境；通过回归分析与蒙特卡洛模拟处理排放数据，"
    "评估替代TRU技术与运营实践的效果。",

    "本文的主要贡献在于把理论层面的温室气体减排策略与真实物流环境中的实证发现连接起来，为政策制定者与产业"
    "相关方提供可操作的洞见。这些洞见可支持冷链物流中的可持续技术采纳、行为干预与监管规划。本文还利用二级"
    "排放数据、政策文件与运营报告，对伦敦与苏格兰两个英国区域的冷链物流进行了基于模拟的对比分析，从而在文献"
    "层面作出贡献。此类实用且以数据为依据的策略的重要性，正日益得到学界与产业界的共同认可[5,8,9]。",

    "本文共分六节。引言之后是关于冷链物流的文献综述，聚焦造成温室气体排放的关键因素与现行绿色实践的有效性，"
    "以识别冷链物流的研究缺口；研究方法部分说明数据采集与分析方法的选择依据；其后依次为结果、讨论与建议、结论。",
]

RELATED_P1 = (
    "文献综述聚焦TRU的环境影响、替代技术以及冷链物流中的绿色物流策略。为强化本研究的概念基础、弥补文献综述"
    "中识别出的结构性缺口，本文构建了文献矩阵（表1）。该矩阵汇总了冷链物流领域的关键研究，突出其研究目标、"
    "方法、发现、实际应用与未来方向，以确保对相关研究进行系统化的组织与比较[10]。矩阵厘清了支撑本研究的学术"
    "脉络，并勾勒出本文试图填补的方法与主题缺口。"
)

RELATED_P2 = (
    "多项研究构建了新的模型与算法以优化路径、降低成本并减少排放。例如，Yao等[11]采用改进蚁群优化（IACO）"
    "算法求解车辆路径问题（VRP），在减少排放的同时提升保鲜措施。这些方法表明，把碳排放与实时交通纳入考虑，"
    "可以使物流更绿色、更具成本效益[12]。Bin等[13]强调了保鲜投入的重要性，Shashi等[14]聚焦射频识别（RFID）"
    "技术的作用。此外，Shi等[15]论证了集成实时数据管理冷链物流的附加价值。"
)

RELATED_P3 = (
    "表1的文献矩阵提供了单项层面的洞见，而对这些成果加以综合，则可揭示与本文分析相关的、反复出现的研究构念。"
    "表2给出了支撑本文案例研究的关键构念的跨研究映射，归纳了冷链物流的研究缺口：多数研究假设车速恒定，仅针对"
    "单一配送中心与单一车型，限制了现实适用性[11,16]；它们常常忽视交通条件变化的影响[12]，也忽视多品类货物与"
    "多种物流设置[13]。此外，物联网（IoT）与5G等新技术的集成[17]以及企业间协作策略的探索[14]未被充分研究。"
    "未来研究应通过纳入多样的真实条件、先进技术以及更广的物流网络来弥补这些缺口，以构建更稳健、更具适应性的"
    "冷链物流。"
)

RELATED_P4 = (
    "然而，现有大量文献依赖仿真或模型，未能充分反映真实世界的复杂性，如变化的交通、多品类装载与不一致的区域"
    "政策。基于运营案例、使用既有基础设施比较城市与乡村情境的实证研究明显缺乏。总体而言，本节凸显了冷链物流"
    "研究中反复出现的若干构念，例如TRU的技术有效性（电动与低温系统）、路径优化与排放追踪等运营策略，以及影响"
    "技术采纳的监管或成本因素。既有研究大多基于模型、聚焦孤立环境，缺乏跨区域、面向真实世界的对比证据，据此"
    "本文开展案例研究分析，以在理论模型与实际应用之间架起桥梁。"
)

METHOD = [
    "本研究采取务实主义研究哲学，旨在把理论洞见与真实世界中降低冷链物流排放的实践相连接[19,20]。研究选择"
    "多案例设计，以考察不同的地理、经济与政策环境如何塑造英国的温室气体排放结果与物流策略。案例研究尤其适合"
    "本课题，因为它允许对TRU排放、运营行为与监管响应等复杂且情境特定的现象进行深入理解[21]。在物流与环境建模"
    "领域既有方法的基础上[14,17]，本研究使用蒙特卡洛模拟与时间序列模型探索排放情景与运营波动。尽管研究结论"
    "基于二级数据、不具备统计意义上的可推广性，但基于案例的方法提供了分析深度，并支持提出实用的、区域特定的"
    "建议[22,23]。",

    "两个案例的选择旨在代表英国境内形成对照的物流与环境条件。伦敦代表高度城市化、环境监管严格的情境，而"
    "苏格兰代表半乡村情境且区域内对绿色物流投入较大[24]。双案例设计支持在不同物流环境下对技术采纳与减排策略"
    "进行对比分析。数据取自伦敦交通局（TfL）关于大伦敦地区TRU排放的报告[25]、苏格兰交通局委托的Zemo "
    "Partnership排放测试报告[23]，以及苏格兰政府关于气候规划与基础设施投资的政策简报[24]。这些文件提供了排放"
    "指标（如CO2、NOx、PM）、运营统计（如车辆小时数、燃油消耗、箱门开启时间）以及技术升级的成本预测。",

    "案例研究虽能提供丰富的情境洞见，但也存在局限：结论未必可广泛推广，且受既有二级数据的可得性与范围影响。"
    "尽管如此，该方法仍适合用于研究区域情境下新兴技术与运营策略在冷链物流中的应用。",
]

LONDON = [
    ("p", "伦敦的冷链物流在严格的环境管控与密集的配送网络下运行。伦敦交通局对柴油动力TRU进行了调查，并试点了"
          "液氮系统等替代方案。该地区冷藏配送量巨大，且小型TRU（功率低于19 kW）免于Euro VI标准约束，构成显著"
          "的排放挑战[22]。伦敦25,500辆温控车辆中，3,500辆使用柴油动力TRU，其中71%运行多温区隔间。尽管出现了"
          "新技术，这些机组大多低于监管门槛，因而得以持续排放。"),
    ("p", "低温（液氮）系统等替代TRU表现出显著的减排效果：CO2排放最多可降低80%，NOx与PM排放最多可降低100%。"
          "这些结果印证了Bai等[12]的发现——在真实交通条件下把替代TRU引入城市物流具有环境效益。图1展示了替代"
          "TRU技术减排的趋势分析。"),
    ("fig", "fig01", 14.5, "图1. 采纳替代TRU技术的减排趋势分析"),
    ("p", "蒙特卡洛模拟（图2a、2b）用于对运营条件下TRU的NOx与PM排放进行概率波动建模。这些模拟揭示了环境温度、"
          "车辆载荷与怠速模式所导致的变异性，其分析沿用Ji等[17]评估排放不确定性的方法。回归分析被用于比较"
          "Euro VI标准与非道路移动机械（NRMM）第五阶段标准（图3）。图3显示，TRU主要采用的NRMM第五阶段发动机的"
          "NOx与PM排放显著高于Euro VI发动机，前者NOx最高达后者的16倍、PM最高达40倍。针对道路车辆的Euro VI标准"
          "大幅降低了排放；相反，NRMM监管滞后导致包括TRU在内的非道路设备排放水平居高不下[18]。这些较高的排放"
          "水平——尤其来自柴油动力制冷机组——构成了冷链物流排放的主要部分。这支持了Aikins与Ramanathan[18]的"
          "结论：非道路物流机械的监管缺口导致城市环境中不成比例的排放。"),
    ("figpair", "fig02a", "fig02b", 6.8, 6.8, "（a）NOx排放　　　　（b）PM排放",
     "图2. 运营车辆排放的蒙特卡洛模拟"),
    ("fig", "fig03", 13.8, "图3. Euro VI标准与NRMM第五阶段标准对比"),
    ("p", "图4的时间序列分析表明，改用浅色冷藏车厢体可在十年间实现每年2,000吨CO2的减排，原因在于浅色车身吸热"
          "更少。该结果与冷藏车温度管理研究一致[24]。Oliveto等[24]指出，浅色表面反射更多太阳能，从而使制冷需求"
          "下降约10%–20%；由于制冷系统负担减轻，这直接带来节能与CO2减排。对NOx排放的时间序列分析显示，采用优化"
          "路径的低排放车辆（LEV）NOx每年下降5%（图5），十年累计将带来可观的NOx削减。Bai等[12]认为，基于实时"
          "交通条件为低排放车辆优化路径可显著降低NOx排放与配送成本，凸显了在城市物流中为绿色技术配置优化路径的"
          "环境效益。为低排放车辆优化路径还被证明能激励车队运营者采纳更绿色的技术，放大环境效益。"),
    ("fig", "fig04", 13.3, "图4. 伦敦浅色冷藏车厢体随时间积累的CO2减排量"),
    ("fig", "fig05", 13.3, "图5. 伦敦为低排放车辆规划优先路线后NOx排放随时间的下降"),
]

SCOTLAND = [
    ("p", "苏格兰的物流网络包含穿越乡村与区域间的长距离干线。在苏格兰交通局支持下，Zemo Partnership评估了柴油"
          "动力辅助TRU（auxTRU）的排放，并在真实季节条件下评价了升级策略[25]。排放测试在半挂车与小型重型货车上"
          "进行，覆盖夏季与冬季工况，TRU年运行时间为1,500–4,200小时。结果（图6）显示NOx排放每年下降20%，十年间"
          "从45 g/h降至约8 g/h。"),
    ("fig", "fig06", 12.4, "图6. 苏格兰采用新TRU技术后NOx排放随时间的下降"),
    ("p", "上述年度降幅与Shi等[15]的结论一致，后者指出由柴油转向电动TRU可在NOx、PM与CO2排放方面带来显著环境"
          "收益。蒙特卡洛模拟（图7）刻画了不同采纳情景下的变异性，进一步支持了Ji等[17]所采用的随机建模方法。"),
    ("fig", "fig07", 12.1, "图7. 苏格兰十年后NOx减排量的蒙特卡洛模拟"),
    ("p", "图8显示TRU运行小时数与累计排放之间存在直接关系。例如，年运行4,200小时的车辆每年排放的NOx高达"
          "189,000 g，说明TRU长时间运行与高排放负荷之间存在强关联，在非城市线路上尤为如此[12]。燃油消耗也随箱门"
          "开启时间延长而上升，从5分钟时的1.7 L/h增至20分钟时的2.0 L/h（图9）。分析表明，运营层面的调整（如减少"
          "开门次数）可带来燃油节省与CO2减排。通过运营改变（如限制配送期间的箱门开启）提升TRU效率，可降低燃油"
          "使用与温室气体排放[10,21]。"),
    ("fig", "fig08", 11.0, "图8. 苏格兰按运营小时数计算的年度NOx排放"),
    ("fig", "fig09", 12.0, "图9. 苏格兰燃油消耗与箱门开启时间的关系"),
    ("p", "图10详列了将TRU车队改装至NRMM第五阶段标准的成本，介于1,400万至2,100万英镑之间，可使NOx排放从"
          "45 g/h降至7.5 g/h。这一排放控制投资的合理性由公共健康收益与长期监管合规共同支撑[18]。向NRMM第五阶段"
          "标准过渡，对于降低TRU等非道路移动机械的环境足迹至关重要；遵循严格的排放标准可显著削减NOx与颗粒物"
          "排放[18]。Hagan等[26]估计，车队改装的成本可由长期公共健康收益与空气质量法规合规性所抵消。"),
    ("fig", "fig10", 11.4, "图10. 苏格兰为满足新排放标准的改装总成本"),
]

CROSSCASE = [
    "伦敦与苏格兰两个案例呈现出相互对照又彼此互补的冷链物流减排路径。伦敦侧重技术采纳（如低温TRU）、路径策略"
    "与行为干预（如箱门开启时间）；苏格兰则优先关注运营小时数、柴油TRU改装以及效益—成本比的提升。两个案例都"
    "说明，需要反映地理、经济与政策差异的情境化策略。表3给出了伦敦与苏格兰案例的构念映射。对比显示，两地均以"
    "降低冷链物流排放为目标，但其策略由城市密度、线路长度与政策侧重等不同的本地因素驱动。要针对不同情境设计出"
    "有效的低排放物流系统，必须对技术、运营与监管三类杠杆形成组合式理解。",
]

DISCUSSION = [
    "伦敦与苏格兰的案例展示了两种由情境驱动的冷链物流减排策略。伦敦优先引入先进TRU技术与路径优化，借助低温系统"
    "与浅色冷藏车厢体实现了CO2、NOx与PM的显著削减。伦敦的做法凸显了技术创新与路径效率的重要性；为低排放车辆"
    "优化配送路径，既能在降低排放的同时压减运营成本[12]。苏格兰则聚焦柴油辅助TRU的排放，评估改装以满足NRMM"
    "第五阶段标准的运营与经济可行性。苏格兰模式凸显了TRU长时间运行的排放影响，以及简单行为调整（如减少配送期间"
    "箱门开启时间）的收益。这类行为干预虽技术含量低，却能产生可测量的节能效果并支持温度稳定[27]。两种路径的差异"
    "与区域优先事项相吻合：伦敦关注城市空气质量，苏格兰关注运营韧性。",

    "伦敦所采用的多污染物建模与英国国家电网ESO设定的更广泛脱碳目标相一致[28]，可支撑更整体的政策框架。苏格兰聚焦"
    "NOx削减，体现的是公共健康导向的议程，与WHO强调降低二氧化氮排放的立场一致[29–31]。两个案例中的蒙特卡洛模拟"
    "通过纳入运行小时数与环境条件的不确定性，实现了更贴近现实的预测。",

    "监管框架的对比揭示了道路机械与非道路机械排放标准之间的落差。Euro VI法规压低了商用车排放，而NRMM第五阶段"
    "标准对TRU等仍相对宽松[18]。把柴油TRU改装至第五阶段标准需要大量投资，但可带来NOx排放的大幅削减[25]。"
    "Aikins与Ramanathan[19]认为，长期健康收益与监管一致性使这类投资物有所值。",

    "为实现国家冷链可持续目标，英国必须通过财政激励与监管支持推动电动、混合动力与低温TRU的采纳。例如低温机组可"
    "在维持温度控制的同时消除NOx与PM排放[31]；柴电混合动力系统在电力充电基础设施有限的农村运营中更具可行性[15]。"
    "此外，在全国范围（尤其是关键城市枢纽）投资充电站，对加速技术采纳不可或缺。",

    "对排放与温度数据的实时监测可提升透明度并保障冷链完整性。TRU应配备传感器，在配送全程追踪排放与内部温度；"
    "集成区块链技术可确保可追溯性与监管合规[32]。此类系统有助于同时保障食品安全与碳责任。运营层面的改变——优化"
    "配送时刻表、使用动态路径规划工具、对司机开展生态驾驶培训——可进一步降低排放[33,34]。减少怠速、缩短箱门开启"
    "时间有助于节能与保温，并降低油耗与腐败风险[35–37]。车队运营者应在技术升级之外优先采取这些低成本干预[36,38]。",

    "最后，英国政府应为TRU采纳Euro VII标准，并分阶段实施，以便小型运营者有足够的时间与资源完成适应[38]。针对TRU"
    "改装与升级的资金支持，必须包含保障运输过程中温度稳定的条款[39]。分阶段的时间表可确保在实现减排的同时不牺牲"
    "易腐食品的品质与安全[40]。",
]

CONCLUSION = [
    "本研究考察了降低冷链物流温室气体排放的策略，重点关注伦敦与苏格兰的真实案例。结果表明，通过采纳替代TRU技术、"
    "改进运营并实施区域特定策略，CO2、NOx与PM排放有显著下降空间。伦敦以低温系统与优化路径推进创新，苏格兰则聚焦"
    "柴油TRU改装并解决长时间运营问题。这些互补路径说明，冷链物流减排不存在放之四海而皆准的方案，必须依据本地基础"
    "设施与政策情境量身定制。",

    "本研究结果为物流企业和政策制定者提供了可操作的洞见。对企业而言，在城市场景采用低温或电动TRU可大幅削减本地"
    "污染物，并有助于满足日趋严格的排放法规；对农村运营者而言，改装柴油TRU在中短期仍是务实方案。减少箱门开启时间、"
    "优化配送时刻表、培训司机生态驾驶等运营改变属于低成本干预，可提升燃油效率并维持温度完整性。对政策制定者而言，"
    "上述发现凸显了在各类车辆之间统一法规、并为可持续TRU采纳提供定向激励的必要性。全国范围的充电基础设施投资与"
    "合规改装补贴，对冷链长期脱碳至关重要。",

    "本文对区域策略做了基础性比较。未来研究应通过实地调研、访谈以及在多样物流环境中直接追踪排放来获取一手数据；"
    "应把电动、混合动力与低温等替代TRU系统的长期成本—收益分析扩展到全生命周期排放与维护成本；还需探索可再生能源"
    "与TRU运行的集成，并评估人工智能（AI）与区块链在实时排放监测、合规与供应链透明度方面的作用。这些方向可进一步"
    "支撑物流行业向韧性、低碳转型。",
]

# ---------------- 表1 文献综述矩阵 ----------------
T1_HEAD = ["研究", "目标", "方法", "发现", "研究展望", "实际应用"]
T1_ROWS = [
    ["Yao等[11]",
     "聚焦碳排放的绿色车辆路径问题",
     "采用改进蚁群优化（IACO）算法与车辆路径模型，仿真中国冷链物流运营",
     "提高碳税可减少碳排放但增加成本；保鲜投入可同时降低成本与排放，从而改善客户满意度；绿色配送策略与适当的碳税政策有助于减排并增强经济效益。",
     "研究不同车型与多配送中心的车辆路径问题，验证模型参数，探索其他启发式算法与深度学习方法",
     "投入保鲜措施；在设定碳税水平时权衡环境与经济因素"],
    ["Ning等[16]",
     "碳税机制下冷链配送路径优化",
     "采用量子细菌觅食优化（QBFO）算法对中国冷链物流运营进行仿真，以13家超市为对象",
     "QBFO算法有效优化了配送路径，同时降低碳税与综合成本；其收敛速度与优化能力优于经典算法；最短配送路径并不能使碳税与综合成本最小化。",
     "探索交通拥堵、车辆故障等未知与不确定干扰事件对总成本与碳税成本的影响",
     "通过优化配送路径实现碳排放与综合成本最小化；关注碳税机制对物流运营的影响"],
    ["Ji等[18]",
     "考虑碳排放与随机需求的二级农业冷链物流鲁棒优化（RO）方法",
     "以线性规划（LP）模型与三种鲁棒优化模型（R-盒、R-多面体、R-椭球）分析中国长三角地区某冷链物流企业的运营记录",
     "鲁棒优化模型能在保持鲁棒性的同时处理不确定性；R-椭球模型结果最好，随碳税提高同时改善成本与环境效益；鲁棒优化模型克服了线性规划模型处理不确定性的局限，显示出有效性与鲁棒性。",
     "探索鲁棒优化模型在不同物流场景中的应用，并结合物联网与5G等先进技术进一步提升鲁棒性与效率",
     "采用鲁棒优化模型管理不确定性并优化配送路径；考虑提高碳税以促进更高效、更环保的物流实践"],
    ["Bin等[13]",
     "基于中国果蔬碳足迹的冷链物流模式选择",
     "采用生命周期评价计算冷链各环节碳排放；基于能量平衡方程的实证分析，研究不同运输时间下的冷藏运输方式",
     "1 kg果蔬排放0.098 kg CO2，其中82%来自运输。预冷果蔬在5小时内运输宜采用保温运输；运输时间在5至60小时之间的产品宜采用冷库运输；时效更长时机械制冷效率较高。小型车与冷藏车排放是重型卡车的三倍；增加保温层厚度可降低排放。",
     "探索具有更高能效比的先进制冷技术、制冷剂与优化模型，包括实时数据与物联网",
     "按运输时间选择运输方式并改进保温层；支持高效制冷技术与冷链物流碳排放标准的发展"],
    ["Bai等[12]",
     "考虑实时路况的冷链物流低碳车辆路径问题",
     "采用非支配排序遗传算法II（NSGA-II）求解优化模型，获得配送成本与碳排放的Pareto前沿解集",
     "与传统模型相比，在路径模型中纳入实时交通数据可大幅降低冷链物流的碳排放与配送成本。",
     "结合实时数据与先进物联网技术，探索多车型路径与多配送中心问题",
     "纳入实时路况的路径策略可提升效率、减少排放并支持低碳物流行动"],
    ["Shi等[15]",
     "面向可持续冷链物流的智能绿色调度系统（IGSS-CCL）",
     "基于Dijkstra算法与NSGA-III的两阶段优化算法进行性能分析",
     "该研究有效整合资源实现最优调度，降低了成本、碳排放与所用车辆数量；智能绿色调度系统中的多目标优化促进了资源节约、环境保护与可持续发展，优于传统单目标优化方法。",
     "面向不同物流场景，探索与实时数据相结合的多目标优化先进算法",
     "该系统可作为调度运营管控与监督的决策支持工具"],
    ["Aikins和Ramanathan[19]",
     "英国食品供应链中的碳足迹因子",
     "使用多元回归（MLR）与随机前沿分析（SFA）分析英国国家统计局与FAOSTAT的1990—2014年二级数据，识别英国食品供应链CO2排放的影响因素",
     "运输与销售/配送是CO2排放的关键因素。英国物流环节的高效流程有助于降低CO2排放。",
     "使用全口径生命周期评价工具，从社会、经济、监管与环境影响维度评估英国食品供应链的可持续性影响",
     "采用低碳实践与可再生能源，提升物流运营效率"],
]
T1_WIDTHS = [900, 1250, 1550, 2250, 1150, 1212]

# ---------------- 表2 关键构念跨研究映射 ----------------
T2_HEAD = ["研究", "TRU技术", "路径优化", "排放度量", "运营行为", "政策/成本因素"]
T2_ROWS = [
    ["Yao等[11]", "×", "√", "√", "×", "√"],
    ["Ning等[16]", "×", "√", "√", "×", "√"],
    ["Shi等[15]", "√", "×", "√", "√", "×"],
    ["Bai等[12]", "×", "√", "√", "√", "×"],
    ["Bin等[13]", "√", "×", "√", "×", "×"],
    ["Aikins和Ramanathan[18]", "×", "×", "√", "×", "√"],
]
T2_WIDTHS = [2012, 1260, 1260, 1260, 1260, 1260]
T2_NOTE = "注：“√”=该研究已覆盖；“×”=未覆盖。"

# ---------------- 表3 跨案例构念映射 ----------------
T3_HEAD = ["构念", "伦敦（伦敦交通局）", "苏格兰（Zemo/苏格兰交通局）"]
T3_ROWS = [
    ["TRU技术替代方案", "√", "√"],
    ["路径规划/优先通行路线", "√", "×"],
    ["运营行为（箱门开启时间、使用小时数）", "√", "√"],
    ["排放度量（CO2、NOx、PM）", "√", "√"],
    ["改装策略的成本—效益", "×", "√"],
    ["监管对比（Euro VI与NRMM）", "√", "√"],
]
T3_WIDTHS = [4212, 2050, 2050]

# ---------------- 英文参考文献（40 条，按原文顺序） ----------------
REFERENCES = [
    "Wang, S.; Tao, F.; Shi, Y. Optimization of location-routing problem for cold chain logistics considering carbon footprint. Int. J. Environ. Res. Public Health 2018, 15, 86.",
    "James, S.J.; James, C. The food cold-chain and climate change. Food Res. Int. 2010, 43, 1944-1956.",
    "Hsiao, Y.H.; Chen, M.C.; Chin, C.L. Distribution planning for perishable foods in cold chains with quality concerns: Formulation and solution procedure. Trends Food Sci. Technol. 2017, 61, 80-93.",
    "Jedermann, R.; Ruiz-Garcia, L.; Lang, W. Spatial temperature profiling by semi-passive RFID loggers for perishable food transportation. Comput. Electron. Agric. 2009, 65, 145-154.",
    "McKinnon, A.C.; Piecyk, M.I. Setting targets for reducing carbon emissions from logistics: Current practice and guiding principles. Carbon Manag. 2012, 3, 629-639.",
    "Montanari, R. Cold chain tracking: A managerial perspective. Trends Food Sci. Technol. 2008, 19, 425-431.",
    "Aung, M.M.; Chang, Y.S. Temperature management for the quality assurance of a perishable food supply chain. Food Control 2014, 40, 198-207.",
    "Woellner, R.A.; Voorhees, J.; Bell, C.L. International Environmental Risk Management: A Systems Approach, 2nd ed.; CRC Press: Boca Raton, FL, USA, 2020.",
    "Bortolini, M.; Faccio, M.; Ferrari, E.; Gamberi, M.; Pilati, F. Fresh food sustainable distribution: Cost, delivery time, and carbon footprint three-objective optimisation. J. Food Eng. 2016, 174, 56-67.",
    "Webster, J.; Watson, R.T. Analyzing the past to prepare for the future: Writing a literature review. MIS Q. 2002, 26, R13.",
    "Yao, Q.; Zhu, S.; Li, Y. Green vehicle-routing problem of fresh agricultural products considering carbon emission. Int. J. Environ. Res. Public Health 2022, 19, 8675.",
    "Bai, Q.; Yin, X.; Lim, M.K.; Dong, C. Low-carbon VRP for cold chain logistics considering real-time traffic conditions in the road network. Ind. Manag. Data Syst. 2022, 122, 521-543.",
    "Liu, B.; Li, J.; Chen, A.; Theodorakis, P.E.; Zhu, Z.; Yu, J. Selection of the cold logistics model based on the carbon footprint of fruits and vegetables in China. J. Clean. Prod. 2022, 334, 130251.",
    "Shashi; Centobelli, P.; Cerchione, R.; Ertz, M. Food cold chain management: What we know and what we deserve. J. Food Eng. 2021, 291, 110247.",
    "Shi, Y.; Lin, Y.; Lim, M.K.; Tseng, M.-L.; Tan, C.; Li, Y. An intelligent green scheduling system for sustainable cold chain logistics. Expert Syst. Appl. 2022, 209, 118378.",
    "Ning, T.; An, L.; Duan, X. Optimization of cold chain distribution path of fresh agricultural products under carbon tax mechanism: A case study in China. J. Intell. Fuzzy Syst. 2021, 40, 10549-10558.",
    "Feilzer, M.Y. Doing mixed methods research pragmatically: Implications for the rediscovery of pragmatism as a research paradigm. J. Mix. Methods Res. 2010, 4, 6-16.",
    "Ji, Y.; Du, J.; Wu, X.; Wu, Z.; Qu, D.; Yang, D. Robust optimization approach to two-echelon agricultural cold chain logistics considering carbon emission and stochastic demand. J. Clean. Prod. 2021, 23, 13731-13754.",
    "Aikins, E.F.; Ramanathan, U. Key factors of carbon footprint in the UK food supply chains: A new perspective of life cycle assessment. Int. J. Oper. Prod. Manag. 2020, 40, 1699-1726.",
    "Morgan, D.L. Paradigms Lost and Pragmatism Regained: Methodological Implications of Combining Qualitative and Quantitative Methods. J. Mix. Methods Res. 2007, 1, 48-76.",
    "Hyde, K.F. Recognising deductive processes in qualitative research. Qual. Mark. Res. 2000, 3, 82-89.",
    "McCarthy, N. Auxiliary Temperature Reduction Units in the Greater London Area. Available online: https://content.tfl.gov.uk/auxiliary-temperature-reduction-units-in-the-greater-london-area.pdf (accessed on 14 June 2024).",
    "Zemo Partnership. Emissions Testing of Two Auxiliary Transport Refrigeration Units: The Results of a Transport Scotland Funded Project to Measure the Baseline Energy Consumption and Emissions Performance of Two Refrigerated Commercial Vehicles. Available online: https://zemo.org.uk (accessed on 20 September 2024).",
    "Oliveto, V.J.; Boyd, C.; Smith, D.; Hughes, M.; Borca-Tasciuc, D.A. Luminescent solar concentrators: A review of nanoengineering opportunities for reducing surface losses. IEEE Trans. Nanotechnol. 2022, 21, 360-366.",
    "Reid, A. Update to the Climate Change Plan-Background Information and Key Issues. SPICe Briefing, Scottish Parliament Information Centre (SPICe). Available online: https://digitalpublications.parliament.scot (accessed on 20 September 2024).",
    "Hagan, R.; Markey, E.; Clancy, J.; Keating, M.; Donnelly, A.; O'Connor, D.J.; Morrison, L.; McGillicuddy, E.J. Non-Road Mobile Machinery Emissions and Regulations: A Review. Air 2023, 1, 14-36.",
    "Valerii, M.; Kovalyov, A.; Saiensus, M. Optimization of the cold supply chain logistics network with an environmental dimension. IOP Conf. Ser. Earth Environ. Sci. 2021, 628, 012018.",
    "National Grid ESO. Introducing Our 2020 Future Energy Scenarios. Available online: https://www.neso.energy/news/introducing-our-2020-future-energy-scenarios (accessed on 20 September 2024).",
    "World Health Organization. WHO Global Air Quality Guidelines. Available online: https://www.who.int/news-room/questions-and-answers/item/who-global-air-quality-guidelines (accessed on 20 September 2024).",
    "Carslaw, D.C.; Murrells, T.P.; Andersson, J. Have vehicle emissions of primary NO2 peaked? Faraday Discuss. 2016, 189, 439-454.",
    "Fu, Q.; Li, J.; Chen, H. Resource scheduling method for optimizing the distribution path of fresh agricultural products under low-carbon environmental constraints. Sci. Program. 2022, 23, 7692135.",
    "Seixas, J.; Simoes, S.; Dias, L.; Kanudia, A.; Fortes, P.; Gargiulo, M. Assessing the cost-effectiveness of electric vehicles in European countries using integrated modelling. Energy Policy 2015, 80, 165-176.",
    "Kouhizadeh, M.; Sarkis, J. Blockchain Practices, Potentials, and Perspectives in Greening Supply Chains. Sustainability 2018, 10, 3652.",
    "Li, Y.; Lim, M.K.; Tseng, M.-L. A green vehicle routing model based on modified particle swarm optimization for cold chain logistics. Ind. Manag. Data Syst. 2019, 119, 473-494.",
    "Zhao, B.; Gui, H.; Li, H.; Xue, J. Cold Chain Logistics Path Optimization via Improved Multi-Objective Ant Colony Algorithm. IEEE Access 2020, 8, 142977-142995.",
    "Wu, J.; Li, Q.; Liu, G.; Xie, R.; Zou, Y.; Scipioni, A.; Manzardo, A. Evaluating the impact of refrigerated transport trucks in China on climate change from the life cycle perspective. Environ. Impact Assess. Rev. 2022, 97, 106866.",
    "Liu, P.; Wang, S. Evolutionary Game Analysis of Cold Chain Logistics Outsourcing of Fresh Food Enterprises with Operating Risks. IEEE Access 2020, 8, 127095.",
    "Ricardo Energy & Environment. Determining the Environmental Impacts of Conventional and Alternatively Fuelled Vehicles Through LCA. Contract Ref. 34027703/2018/782375/ETU/CLIMA.C.4, 13 July. Available online: https://climate.ec.europa.eu/system/files/2020-09/2020_study_main_report_en.pdf (accessed on 20 September 2024).",
    "Meneghetti, A.; Dal Magro, F.; Romagnoli, A. Renewable energy penetration in food delivery: Coupling photovoltaics with transport refrigerated units. Energy 2021, 232, 120994.",
    "Wang, X.; Xia, J.; Zou, J.; Huang, W.; Matetic, M.B.; Bakari, M.; Zhang, X. Pathways toward precise monitoring and low-carbon sustainability in fruit cold chain logistics: A solution enabled by flexible temperature sensing. Mater. Today Sustain. 2023, 24, 100592.",
]

N_PAGES = 17
