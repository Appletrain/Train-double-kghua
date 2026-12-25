# Train double-kghua

> ## ⚠️ 非官方附属模组声明
> 本模组是 **StarRailExpress（残月列车 / The Harpy Express）的非官方附属模组**。
> - 非残月团队官方作品，未经官方认可，与残月团队无任何从属或合作关系；
> - 原模组（StarRailExpress）开源仓库：**[https://github.com/catmoon-train/StarRailExpress](https://github.com/catmoon-train/StarRailExpress)**；
> - 本模组按上游相同的 **GPL-3.0** 协议开源（见 [LICENSE.txt](LICENSE.txt)），并保留上游 LICENSE；
> - 按 GPL-3.0 要求：本模组基于 StarRailExpress 修改，含其派生代码，任何使用/修改/分发必须遵守 GPL-3.0。

## 这是什么

**残月哈比快车（苹果小车）服务器的整合附属模组**，当前版本 **3.5.0**。

一句话：**本模组 = 5 个自研阵营角色 + 10 个自研修饰符 + 游戏内 AI 客服 / 服主运营后台 + 与配套网站的实时数据通道 + 一整套自研皮肤与 K 卡表现层。**

配套网站：**[https://www.kgpaly.cloud/train/](https://www.kgpaly.cloud/train/)**（列车小网站，HABITRAIN v3 视觉）

> 抽奖 / 开箱系统属于第三方作者模组 **`habitrain_lottery`（哈比列车抽奖补齐）**，不是本模组的作品。
> 本模组通过 `habitrain_lottery` 的官方玩家 API 与 `habitrain_lottery_skins` 皮肤提供者入口集成，通过 `habitrain_core` 的 `sre:role_bootstrap` 与 `MatchRestStateApi` 集成。

---

## 🎭 自研角色

全部为**新增角色**，不覆盖上游角色池。命名空间 `western_cowboy`（另有 `huarolemods`）。

### 西部牛仔（`western_cowboy:cowboy`）

- **阵营**：平民
- **决斗**：打开背包花费 **200 金币**，选择 **18 格**内一名玩家发起决斗（不可拉正在疯魔的玩家；安全时间 / 冷却 / 疯魔 / 里世界各有独立提示）；
- **流程**：**双方保留原有职业**（不强制更换为对决者），传送至决斗场地背对背站立，**3 秒倒计时**后在 **35 秒**内先击中对方者获胜；
- **状态同步**：决斗倒计时、对战计时、冷却与护盾层数由服务端通过 `western_cowboy:duel_sync` 同步给客户端专用状态缓存；
- **结算与恢复**：双方恢复原维度、位置与背包，修饰符及胜败死亡仅在原有效对局内恢复/执行；胜者获得可叠加护盾，败者 1 秒后被巫毒魔法杀死。世界级日志（`duel_recovery.json`）配合玩家持久收据处理断线 / 停服 / 崩溃；旧无收据日志、新库存或重启模糊窗口保留待核对，不保证跨文件故障均能自动回滚；
- **特殊事件**：愚者会议 / 难民事件等会强制拉出决斗并还原状态；事件期间无法发起决斗。
- **强制答题**　决斗双方任一人仍有待交试卷时暂停计时。状态通过 SRE 的 `ServerPacketPreconditions.hasPendingForcedProblemSet` 读取，交卷和超时由 SRE 统一处理。

### 演员（`western_cowboy:actor`）

- **阵营**：独赢中立（`CustomWinnerRole`）
- **机制**：开局绑定一名观众；场上存活仅剩演员与观众时进入「谢幕时刻」，演员不受黑灯影响，持有专属道具武器（不可捡拾地面左轮）；
- **胜负与变身**：观众在谢幕前死亡时，演员继承观众的身份/物品/修饰符并继续对局；非影帝观众在谢幕时刻击杀演员时，演员获胜。

### 影帝（`western_cowboy:yidi`）

- **阵营**：独赢中立（`CustomWinnerRole`，紫色 `0xFF9C27B0`）
- **出场与机制**：演员的对立反制角色，有演员的对局以 **4%** 概率生成并绑定为演员的观众（不进常规随机池）；免疫常规环境/摔落/黑暗/中毒与他杀，仅在与演员的谢幕互动中分胜负；
- **获胜条件**：谢幕时刻被演员亲手击杀则影帝存活获胜；若影帝在谢幕前死亡，演员转为失忆患者；若影帝在谢幕时刻意外死亡或演员死亡，则演员获胜。

### 连环杀手（`huarolemods:vengeance_agent`）

- **阵营**：杀手
- **出场**：12 人起，每局 1 人，60% 概率；
- **暗杀委托**：商店购买委托（$30）标记两名随机好人为目标，击杀委托目标获得**双倍报酬**；
- **晶状体**：$125 启用后可透视目标背包（蹲下 + 技能键切换目标，站立 + 技能键打开，冷却 60 秒）；
- **专属武器**：连环之刃，冷却随在场人数增加而缩短（最低 10 秒）。

### 监守者（`western_cowboy:warden`）

- **阵营**：杀手（通过 `sre:role_bootstrap` 注册）
- **出场**：**24 人及以上**对局刷新（jar 独占刷新规则）；局内看不见普通玩家（队友发光可见）；
- **听距与技能**：20 格听距 / 10 格轮廓显形；含深暗回响、音波尖啸、尖啸共鸣、愤怒值与幽匿声爆。

---

## ✨ 自研修饰符（10 个）

每局进入上游 `SREModifier` 随机池，默认出现概率 2000~3000（万分比），同局上限 1 人。

| 修饰符 | 效果 |
| --- | --- |
| **替罪** | 每当有玩家被他人非强制杀死，存活持有者有 **1%** 概率触发替罪：先以同死因、同凶手对替罪者执行死亡管线，**仅在替罪者确认死亡后**才取消原目标死亡（若替罪者被护盾/无敌等机制保下，原目标仍正常死亡） |
| **储能** | 钱包显示 0，隐藏精确余额和差额。阻止小偷、强盗、敛财、强制交易及存折存入，消费与取款照常 |
| **招灾** | 持有者死亡时改变天气：晴 → 雨 → 雷；已是雷则不变 |
| **强运** | 金币净收入额外获得 **15%**，存折取回的本金不计入收入 |
| **忘忧** | 免疫低理智画面遮罩效果 |
| **因果** | 你杀死过的玩家会在你死亡后被重新标注死因 |
| **巨化** | 随机一个身体部位视觉放大 1.5 倍（头部整体，四肢仅加粗） |
| **灵闻** | 任何玩家成功释放技能时收到能量提示 |
| **缄默** | 说话与听力距离最远 **8 格**（对讲机不受影响；大嗓门叠加还原） |
| **爆闪** | 死亡时在原地触发闪光弹效果 |

调试命令：`/cowboy modifier add|remove|list <玩家> <id>`。

---

## 🃏 K 卡 & 🎨 自研皮肤

- **K 卡**：四代卡池实体化收藏卡与展示柜；每次新召唤/佩戴以独立 opaque `rid`、非负整数 `version` 和完整持有快照授权，数字 `reqId` 仅为兼容展示辅助。断线、切世界与皮肤交易/赠送/回收/发放/购买时失效持有缓存；客户端断线同步清空佩戴与展示柜缓存。已有实体纪念卡的赠送玩法保留。
- **自研皮肤（`CowboySkinsRegistrar` → `habitrain_lottery_skins` v3）**：
  - `grenade/yuebing`（玥饼手雷）、`knife/yiyi_blade`（一一刃）、`bat/yiyi_holy_blade`（一一圣刃）、`revolver/kg_revolver`（K 左轮 G）、`revolver/newyear_crimson`（赤焰跨年（元旦限定））、`revolver/newyear_lantern`（瑞雪红灯（元旦限定））、`revolver/newyear_midnight`（零点星河（元旦限定））、`bat/kg_sword`（K 护手剑）。
  - 网络载荷与开箱池钩子保留在 `CowboyMod`，皮肤定义/音效/特效通过 `SkinRegistrar` 统一声明，支持 `/hlt skins reregister`。

---

## ⚙️ 配置与安全边界

| 文件 | 说明 |
| --- | --- |
| `config/npcai-server.json` | 服务端配置（模板 `_template_version: 2`，自动迁移补缺不覆盖旧值）；含 `default_ai_api_url`、`lottery_reward_command`、`web_bridge.{enabled,url,allow_insecure_ws,token,server_id,server_name,server_description,server_address}` |
| `config/npcai-client.json` | 客户端 AI 配置（`ai_api_url` / `coze_api_url` / `coze_token` / `provider`） |
| `config/western_cowboy.json` | 决斗成本（`duelCostGold: 200`）、决斗场中心与结构模板配置 |
| `config/western_cowboy-cratepool-*.json` | 开箱池跟随规则 |

### 双服同步状态

[网站接入说明与展示组件](docs/player-sync/README.md) 支持按服查看 Core 2.7 的同步状态。WebBridge 提供 `playerSync.status` 查询、`server.info` 附加字段和协商后的心跳推送。

### 地图作者写入（Core 配置提交协议 v1）

WebBridge 提供 `map.authors.get` / `map.authors.set`（均要求 `gameId` 为 NPC 管理员，与 `config.get`/`config.set` 一致），用于写 `habitrain_core.json` 的 `modeMapVote.maps.<mapId>.author`（即游戏内地图设置「介绍设置」的地图作者字段，显示在开局登车票上）。写入严格经 Core 2.2.0 的 `ConfigManager.submitPatch` + `ConfigPatch` v1：只提交 `modeMapVote.maps.<id>.author` 的最小 delta，scope 为 `BACKPACK_MAP_VOTE`，支持可选 `baseRevision` 乐观锁（冲突返回 `E_CONFLICT`），作者文本由核心 `MapVoteEntry.normalizeAuthor` 归一化（单行、≤64 字符），由核心完成 schema 校验、原子写盘、`.bak` 轮换与 revision 刷新；不直接改写 `config/habitrain_core.json` 文件，也不修改上游源码。保存成功后按核心 `ConfigSubmissionService` 同序使地图介绍缓存失效、广播 `MapVoteProfilePayload` 与 `FullConfigSyncPayload`，客户端登车票作者即时生效。空字符串表示清除作者（`patch.remove`）；未知地图 ID 整批拒绝、不新建条目；核心版本不含作者字段时返回 `E_UNSUPPORTED`。hello caps 声明 `map.authors`。

### 关键安全与可靠性口径

1. **WebBridge 传输策略（安全优先；网站需同步升级）**：`web_bridge.enabled` 仅在显式为布尔 `true` 时启用（缺失或非布尔值一律默认关闭）。默认允许 `wss://` 以及回环地址（`127.0.0.1` / `localhost` / `[::1]`）的 `ws://`；非回环明文 `ws://` 默认拒绝连接，除非在 `web_bridge.allow_insecure_ws` 显式设为 `true`（默认 `false`）。`config.set` 写入前校验字符串字段类型及 `url`/`allow_insecure_ws` 端点合法性。`WebSocketClient` 串行化发送队列并检查异步 Future，且强制要求 `hello_ok` 后才分发 `req`。回调绑定原服务器、客户端、会话及连接代次，在排队和执行时都复查。
2. **服务端 C2S 鉴权**：管理面板与问卷/反馈/邮件/补偿/小脑/玩家管理 C2S 均校验 `isNpcAdminOrOp`；`op/deop` 严格要求 3 级 OP；角色调整直接调用 `RoleUtils.changeRole` Java API，不再通过 `withPermission(4)` 拼接命令。
3. **休息区与对局传送限制**：统一经公开 API `MatchRestStateApi` + 多世界参赛检查判定，API 不可用时对非管理员 fail-closed 拦截。
4. **持久化结算账本**：资产变更先将参数 SHA-256 摘要与 `IN_PROGRESS` 落盘至 `settlement_ledger.json`；不确定中断或提交失败保留 `NEEDS_RECONCILIATION` 并阻止自动重放。损坏账本失败封闭，不按空表覆盖；已提交去重凭据不按数量淘汰。前置资产与本模组日志不是跨文件原子事务，不保证中途故障可自动补偿；待核对必须由运维对账，禁止换settleId绕过。
5. **可靠事件、战绩/退款队列与K卡授权**：`mail.reward` 与 `game.end` 仅在精确业务 ACK 持久化后移出待确认队列，传输 Future 完成不代表落账；缺 ACK 能力的网站不会收到这两种事件，旧记录保留等待升级。`MatchRecorder` 已按世界隔离，`MatchUploadQueue`（`match_pending.json`，使用既有 `game.matchAck`）与 `CabinetBreakReporter`（`cabinet_broken.json`，使用 `kcard.cabinet.brokenAck`）同样先落盘再发送、支持周期退避重发、损坏/悬空链接失败封闭且移除容量丢旧阈值。`compensation.set` 严格校验非负整数与单封附件上限，投稿邮件优先使用投稿记录持久化的作者 UUID。每次新召唤/佩戴K卡都查询网站，必须原样返回 opaque `rid`、非负账本 `version` 和完整 `items`；30秒过期，旧格式仅展示、不授权。已有实体纪念卡仍可赠送。

6. **邮件与问卷奖励**：发布/补偿网站入口必须稳定`operationId`；世界投递意图先保存，固定Lottery `sendOnce`按操作与收件UUID去重。问卷答案保存后奖励可独立恢复；邮箱结果不确定且已过期、旧无凭据记录保留核对。邮箱确认与K币入队不是网站已落账，不保证两个文件间原子exactly-once。

7. **维护契约与发布限制**：[安全与持久化可执行契约](docs/safety-contracts.md)记录生产入口、错误矩阵、状态/数据格式和回归断言；[资源与发布核对清单](docs/asset-release-checklist.md)记录生成关系与许可缺口。本轮没有部署，完整构建、实际网站升级联调和专服/客户端验收缺一不可。

---

## 💾 存档与数据位置

所有服务端运行期持久化数据均位于**世界存档目录**：`<world>/npctalltome/`（首次启动某世界时会自动从旧版 `<gameDir>/npctalltome/` 幂等复制迁移并写入 `.migrated_to_world` 标记）：

| 数据 | 世界存档路径（`<world>/npctalltome/`） |
| --- | --- |
| 管理员 / 地图组 / 玩家索引 / 称号 / 传送点 / 测试角色 | `npc_admin.json`、`player_map_groups.json`、`players_index.json`、`player_titles.json`、`teleport_points.json`、`test_roles.json` |
| NPC / 反馈 / 问卷 / 投稿 / 邮件与绑定 / 补偿 / 小脑榜 | `npc_data/*.nbt`、`fankui/*.txt`、`diaocha/*.json`、`juesetougao/*.json`、`mail/*.json`、`mail_binding.json`、`compensation_*.json`、`cerebellum_*.json` |
| 决斗恢复 / 结算账本 / 投递意图 / 队列 | `duel_recovery.json`、`settlement_ledger.json`、`mail_delivery_intents.json`、`pending_trades.json`、`trade_repair.json`、`match_pending.json`、`kreward_pending.json`、`mail_reward_pending.json`、`cabinet_broken.json` |
| 展示柜规则 / 一一刃动作开关 | `kcard_cabinet_display.json`、`yiyi_blade_action.json` |
| 第三方 `habitrain_lottery` 资产与邮箱 | `<world>/habitrain_lottery/` |

客户端本地导出文件仍保存于客户端实例目录 `<gameDir>/npctalltome/<subDir>/`。

---

## 📦 依赖与离线构建要求

储能通过 SRE 的 `CoinDisplayApi` 和 `CoinOperationApi` 注册规则。请使用提供 `starrailexpress_coin_api` 的 SRE 及配套 Core，同时更新服务端和客户端。编译使用三仓的 :api 及 SRE、Lottery 的 :legacy-api 公开签名。完整运行包提供实现，客户端和服务端均须使用同批次构建。

| 依赖 | 版本 / 要求 | 说明 / JAR 来源 | 历史构建 SHA-256 |
| --- | --- | --- | --- |
| Minecraft | `1.21.1` | — | — |
| Java | `>= 21` | — | — |
| Fabric Loader | `>= 0.18.2` | Fabric Loom `1.17.13`，Official Mojang Mappings | — |
| Fabric API | `0.116.13+1.21.1` | 匹配 1.21.1 | — |
| Cardinal Components API | `>= 6.1.3` | `base / entity / world / scoreboard` | — |
| `starrailexpress` | `>=5.1.0` | `org.agmas:star_rail_express:5.1.0:api` | — |
| `habitrain_core` | `>=2.2.0` | `com.habitrain.core:habitrain_core:2.2.0:api` | — |
| `habitrain_lottery` | `>=1.3.0` | `com.habitrain.lottery:habitrain_lottery:1.3.0:api` | — |
| `wathe` | `1.3.2` (`>=1.3.2`) | `shared-libs/wathe-1.3.2.jar` | `a74760001784ab95328db55e02af2286f79c9f4bce39fcae3c0c1cbcfe261e1e` |
| `voicechat` | `2.6.18`（本模组建议安装，SRE 5.1.0 要求必装） | `shared-libs/voicechat-fabric-1.21.1-2.6.18.jar` | `cae3bf47d60755c9a44007c93bb79febffac4442b77f779b6fadd5d7c9eceffc` |

工作区使用 Maven 解析 SRE、Core 和 Lottery，优先读取 `mavenLocal()`，配置凭据后可回退到 Appletrain GitHub Packages。同步工作区根目录 `shared-libs/` 中的第三方 JAR，可用 `-PappletrainSharedLibs=<dir>` 或 `APPLETRAIN_SHARED_LIBS` 指定目录。若保留了本模组 `libs/` 下的同名第三方旧包，默认会优先读到旧包。

本地联编时依次在 SRE、Core、Lottery 三个仓库运行 `./gradlew build publishToMavenLocal --no-daemon`，确保使用包含金币、配额、每日商店与衣柜接口的配套版本。然后在本模组目录执行下列命令。Windows PowerShell 使用 `.\gradlew.bat`，依赖已缓存时可追加 `--offline`。

```bash
./gradlew build publishToMavenLocal --no-daemon
```

`build` 包含 `check`，会运行全部 17 项 JavaExec 自测，覆盖商店报价、皮肤注册回滚、取回本金与同刻奖励的结算等场景。只需自测时运行 `./gradlew check --no-daemon`。发布坐标为 `com.kghua.doubletrain:western_cowboy:3.5.3`，工作区成品为 `dist/western_cowboy-3.5.3.jar`。没有工作区 `dist/` 时归集到 `build/release/`。

### 工作区金币联调

完成上述联编后，从本模组目录运行以下独立 GameTest。三个初始化脚本直接读取 Core、Lottery 和本模组各自 `build/devlibs/` 中的 `-dev.jar`，Core 还会读取其 Loom 缓存中的 `player-animation-lib`。联调前请保留这些开发产物。

```bash
cd ../star-rail-express
./gradlew runServer -PlifecycleGameTest -I ../habitrain-core/verification/lifecycle/core.init.gradle -I src/gametest/lottery.init.gradle -I ../train-double-kghua/verification/coins/coins.init.gradle --offline --no-daemon --max-workers=1
```

检查 SRE 的 `build/lifecycle-coins-world/reports/coin-lifecycle.xml` 中的 `cowboycoingametest.livestorageandfortune`。测试在独立世界添加、移除真实修饰符，并验证取回 300 金币且同刻获得 100 金币时只有奖励获得 15 金币加成。

---

## 📁 资源与工具资产清单（P3-01）

- **打包资源**：`src/main/resources/assets/` 共 **384** 个资源文件（K 卡贴图与模型、3D 皮肤烘焙模型/贴图/动画、NPC 模型、监守者特效/音效），`src/main/resources/data/` 共 **8** 个结构与战利品表数据文件。
- **`tools/` 生成与校验脚本**：保留全部 Python 资产烘焙、模型生成、贴图制作、关键帧动画与自检脚本（含 `bake_*.py`、`gen_*.py`、`make_*.py`、`verify_*.py`、`preview_*.py`、`_probe_*.py` 及第三方脚本工具），已清理构建缓存、临时解压 JS、文本报告与预览截图等中间调试产物。
- **许可协议**：保留本模组现有 [GPL-3.0](LICENSE.txt) 声明；第三方前置分别适用其原项目许可。该总声明不证明所有第三方卡图/模型/音效均有再分发授权，未提供的原素材许可不能据此推定。资源组、生成工具对应和发布缺口见[资源与发布核对清单](docs/asset-release-checklist.md)。
