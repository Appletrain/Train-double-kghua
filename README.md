# Train double-kghua

> ## ⚠️ 非官方附属模组声明
> 本模组是 **StarRailExpress（残月列车 / The Harpy Express）的非官方附属模组**。
> - 非残月团队官方作品，未经官方认可，与残月团队无任何从属或合作关系；
> - 原模组（StarRailExpress）开源仓库：**[https://github.com/catmoon-train/StarRailExpress](https://github.com/catmoon-train/StarRailExpress)**；
> - 本模组按上游相同的 **GPL-3.0** 协议开源（见 [LICENSE.txt](LICENSE.txt)），并保留上游 LICENSE；
> - 按 GPL-3.0 要求：本模组基于 StarRailExpress 修改，含其派生代码，任何使用/修改/分发必须遵守 GPL-3.0。

## 这是什么

**残月哈比快车（苹果小车）服务器的整合附属模组**，当前版本 **3.4.101**。

一句话：**本模组 = 5 个自研阵营角色 + 10 个自研修饰符 + 游戏内 AI 客服 / 服主运营后台 + 与配套网站的实时数据通道 + 一整套自研皮肤与 K 卡表现层。**

配套网站：**[https://www.kgpaly.cloud/train/](https://www.kgpaly.cloud/train/)**（列车小网站，HABITRAIN v3 视觉）

> 抽奖 / 开箱系统属于第三方作者模组 **`habitrain_lottery`（哈比列车抽奖补齐）**，不是本模组的作品。
> 本模组通过 `habitrain_lottery` 的官方玩家 API 与 `habitrain_lottery_skins` 皮肤提供者入口集成，通过 `habitrain_core` 的 `habitrain:role_extensions` 与 `MatchRestStateApi` 集成。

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

- **阵营**：杀手（通过 `habitrain:role_extensions` 注册）
- **出场**：**24 人及以上**对局刷新（jar 独占刷新规则）；局内看不见普通玩家（队友发光可见）；
- **听距与技能**：20 格听距 / 10 格轮廓显形；含深暗回响、音波尖啸、尖啸共鸣、愤怒值与幽匿声爆。

---

## ✨ 自研修饰符（10 个）

每局进入上游 `SREModifier` 随机池，默认出现概率 2000~3000（万分比），同局上限 1 人。

| 修饰符 | 效果 |
| --- | --- |
| **替罪** | 每当有玩家被他人非强制杀死，存活持有者有 **1%** 概率触发替罪：先以同死因、同凶手对替罪者执行死亡管线，**仅在替罪者确认死亡后**才取消原目标死亡（若替罪者被护盾/无敌等机制保下，原目标仍正常死亡） |
| **储能** | 金币被「储存」：HUD 不显示余额，小偷/强盗/存折无法直接取用；消费与取出照常 |
| **招灾** | 持有者死亡时改变天气：晴 → 雨 → 雷；已是雷则不变 |
| **强运** | 每次获得金币额外获得 **15%** |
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
  - `grenade/yuebing`（玥饼手雷）、`knife/yiyi_blade`（一一刃）、`bat/yiyi_holy_blade`（一一圣刃）、`revolver/kg_revolver`（K 左轮 G）、`bat/kg_sword`（K 护手剑）。
  - 网络载荷与开箱池钩子保留在 `CowboyMod`，皮肤定义/音效/特效通过 `SkinRegistrar` 统一声明，支持 `/hlt skins reregister`。

---

## ⚙️ 配置与安全边界

| 文件 | 说明 |
| --- | --- |
| `config/npcai-server.json` | 服务端配置（模板 `_template_version: 2`，自动迁移补缺不覆盖旧值）；含 `default_ai_api_url`、`lottery_reward_command`、`web_bridge.{enabled,url,allow_insecure_ws,token,server_id,server_name,server_description,server_address}` |
| `config/npcai-client.json` | 客户端 AI 配置（`ai_api_url` / `coze_api_url` / `coze_token` / `provider`） |
| `config/western_cowboy.json` | 决斗成本（`duelCostGold: 200`）、决斗场中心与结构模板配置 |
| `config/western_cowboy-cratepool-*.json` | 开箱池跟随规则 |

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

| 依赖 | 版本 / 要求 | 说明 / JAR 来源 | 本次构建 SHA-256 |
| --- | --- | --- | --- |
| Minecraft | `1.21.1` | — | — |
| Java | `>= 21` | — | — |
| Fabric Loader | `>= 0.18.2` | `gradle/wrapper` + `gradle.properties` | — |
| Fabric API | `0.116.13+1.21.1` | 匹配 1.21.1 | — |
| Cardinal Components API | `>= 6.1.3` | `base / entity / world / scoreboard` | — |
| `starrailexpress` | `4.3.0` (`~4.3.0`) | `libs/star_rail_express-4.3.0.jar` | `6328fae523df02b70c6913768cb89bf380eaeb4ff0fb52de860954fabef1b4f8` |
| `wathe` | `1.3.2` (`>=1.3.2`) | `libs/wathe-1.3.2.jar` | `0d5770878b5431c610ac9a48c0b945910c2d28a4517f41c2f9f9f79f9339b241` |
| `habitrain_core` | `2.0.39` (`>=2.0.39`) | `libs/habitrain_core-2.0.39.jar` | `71a59c07bc9c4708fa76f220c542b9f4f3b6e868c6cdce476ae182a7abf68799` |
| `habitrain_lottery` | `1.1.66` (`>=1.1.66`) | `libs/habitrain_lottery-1.1.66.jar` | `60d4632c71d8b7159780eee97abda5835050c703920e4c9ef01b16986093a7fe` |
| `voicechat` | `2.6.18`（目标插件为`suggests`；固定SRE 4.3.0本体要求必装） | `libs/voicechat-fabric-1.21.1-2.6.18.jar` | `cae3bf47d60755c9a44007c93bb79febffac4442b77f779b6fadd5d7c9eceffc` |

运行校验与构建（Linux / macOS；须在正常执行权限下运行）：

```bash
./gradlew check --no-daemon
```

```bash
./gradlew build --no-daemon
```

`check` 自动执行 `build.gradle` 中列出的离线 JavaExec 自测套件（含原六项及本轮故障/重启回归）；普通 `Test` 任务禁用不代表自测可跳过。构建输出主 JAR 位于 `build/libs/Train double-kghua-3.4.101.jar`。源码存在和历史产物不等于本轮编译或测试通过，具体执行结果见修复复核报告。

---

## 📁 资源与工具资产清单（P3-01）

- **打包资源**：`src/main/resources/assets/` 共 **384** 个资源文件（K 卡贴图与模型、3D 皮肤烘焙模型/贴图/动画、NPC 模型、监守者特效/音效），`src/main/resources/data/` 共 **8** 个结构与战利品表数据文件。
- **`tools/` 生成与校验脚本**：保留全部 Python 资产烘焙、模型生成、贴图制作、关键帧动画与自检脚本（含 `bake_*.py`、`gen_*.py`、`make_*.py`、`verify_*.py`、`preview_*.py`、`_probe_*.py` 及第三方脚本工具），已清理构建缓存、临时解压 JS、文本报告与预览截图等中间调试产物。
- **许可协议**：保留本模组现有 [GPL-3.0](LICENSE.txt) 声明；第三方前置分别适用其原项目许可。该总声明不证明所有第三方卡图/模型/音效均有再分发授权，未提供的原素材许可不能据此推定。资源组、生成工具对应和发布缺口见[资源与发布核对清单](docs/asset-release-checklist.md)。
