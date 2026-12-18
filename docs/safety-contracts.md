# 安全与持久化可执行契约

本目标不是Trellis注册的Core包，维护契约保存在目标docs。适用固定SRE 5.1.0、Core 2.2.0、Lottery 1.3.0；同版本不同SHA-256不能混用。完整构建/运行验收结果另见临时目录修复复核报告，本文件不声明测试通过。

## 1. Scope / Trigger

本轮触发跨层请求、世界级日志、外部资产API和提供者注册事务变更。Mike已选择安全优先：不为旧网站兼容牺牲业务确认或动作关联；网站升级细则见交付的《Train-double-kghua-网站升级交接文档.md》。不改网站、前置、版本及真实存档。

## 2. Signatures

- `ConnectionScope(Object server,Object client,long epoch,long generation)`：`matches`必须比较对象身份与两计数；`dispatch(Executor,Supplier<ConnectionScope>,Runnable)`排队前/执行时复查，拒绝主线程后不在网络线程fallback。
- `DurableOutbox(Path,Function<JsonObject,String>)`：`enqueue`先持久候选；`acknowledge`先持久完成凭据再移pending；`due`/`dispatchDue`限量退避，不由发送完成调用删除。`MatchUploadQueue`与`KRewardQueue`/`MailRewardQueue`共用此存储保证。
- `MatchRecorder`按`ServerLevel`维护草稿与待定稿映射；`CabinetBreakReporter`通过`NOFOLLOW_LINKS`核查文件并采用候选先写盘与周期退避重发。
- `CowboyLog`独立持有`western_cowboy`日志实例，避免离线恢复/规则类触发`CowboyMod`静态实体注册。
- `KRewardQueue.enqueue(roundId,winner,players)`、`MailRewardQueue.enqueueAndSend(gameId,mailId,coins)`返回boolean：持久成功不是网站已落账。
- `SettlementLedger.start(operation,settleId,canonicalParameters)`返回`Transaction`：通过`mutate(stage,Action)`在每次资产API前写阶段意图，`execute`区分预检/写后异常，`commit`才形成COMMITTED；`afterCommit`失败不翻转已提交结论。
- `SettlementArguments.integer(JsonObject,String,int)`/`longInteger(JsonObject,String,long)`：只接受范围内JSON数值整数，仅真正缺字段才使用默认值；小数、字符串、null、溢出均`E_VALIDATION`。
- `KcardOwnershipCache.issueQuery`/`encodeRid`、`setPending[Wear]`、`acceptHoldings`、`takePending`：展示快照和授权快照分离，完整opaque rid精确匹配，动作一次消费。
- `DuelRecoveryStore.preparePair`、`recover`、`RecoveryActions`：双方日志/玩家ACTIVE收据确认后才允许清包；恢复按库存/位置/词条/玩家落盘/日志确认逐步推进。
- `SkinProviderScope.run(provider,skins,ids,names,Runnable)`：整个提供者回调事务；`availableOnSuccess`延后发布；事务通过 SRE 公开接口管理皮肤注册表。
- `MailService.publish(...,List<String> playerNames,String operationId)`、`NpcAiMod.sendCompensation(server,uuid,beCount,operationId)`：网站发布/补偿必须稳定operationId，无键兼容重载拒绝执行。operationId为非blank JSON string、1～256 Java UTF-16 code units，原样不trim；数值用精确int/long解析，cards缺失/null为零附件，否则恰好4项合法整数，不截断第五项。
- `MailDeliveryStore.prepare(Payload)`、`process(operationId,recipient,gate,sender,rewards)`及`retry(...)`：持久意图驱动邮箱投递与独立K币补发；`MailBridge.retry(operationId,recipient)`复用原意图。
- `LotteryMailSender`唯一实际邮箱发送适配`com.habitrain.lottery.mail.MailService.sendOnce(UUID,String,MailDraft)`；不降级普通send。`MailService.deliverRecord(record,uuid,name)`供网站、游戏、登录及定时恢复共用。

## 3. Contracts

### 网站

事件信封为`{type:"event",event:{type,data}}`；网站ACK/holdings用`{type:"req",reqId,cmd,args}`，模组回`{type:"resp",reqId,ok,data|error}`。

- `hello_ok.caps`或`ackEvents`声明`game.endAck`/`mail.rewardAck`，未声明则暂停相应事件发送并保留。
- `game.endAck.args.roundId`及`game.matchAck.args.roundId`非空字符串；`mail.rewardAck.args.mailId`与`gameId`必须都非空，不允许宽泛删除。
- `web_bridge.enabled`缺失或非布尔值时按`false`（关闭）处理；`config.set`写前校验字段类型与`WebConfig.isEndpointAllowed(url,allow_insecure_ws)`；`compensation.set`校验非负精确整数与单封附件上限。
- 投稿结算与驳回发信优先使用投稿持久化记录中保存的作者真实UUID，避免同服改名导致错发。
- K卡`args.rid`必须原样回显，`version`（兼容`ledgerVersion`）为非负、精确long范围的JSON数值整数，字符串/小数不授权。`items`必须完整数组；每项显式提供字符串`cardId/finish/back/fx`及非负精确整数`count`，无特效用`fx:"none"`，缺字段不授权。数值reqId不代替rid；同query动作意图不可替换，回包到达后不能补建动作。30秒本地单调时钟窗口；不依赖网站提供可信时间戳。
- 新召唤/佩戴不能读`fresh/owns`直接给物品；取下清pending；断桥、离线、换世界清授权。
- 每世界同局`RoundIds.forRound(world)`供完成奖励与战绩关联，初始化时`resetRound(world)`；不同事件以eventType隔离网站去重。

### 持久层

- `settlement_ledger.json`写v2；合法v1可读，任一损坏/重复/未知状态阻断整表。operation+settleId和参数SHA-256不可替换；不淘汰COMMITTED。旧v1已被旧阈值删除的键无法重建，现存凭据才可迁移保留。
- ledger/repair文件通过NOFOLLOW_LINKS属性读取证明缺失，仅NoSuchFile才可初始化；悬空符号链接不当空表。`pending_trades.json`损坏/不可读/写失败锁写，候选先持久后发布；reset不得覆盖未决凭据，空白旧status保留为pending。repair旧凭据按UUID累计最大sold，不依赖名称大小写。
- `kreward_pending.json`/`mail_reward_pending.json`/`match_pending.json`写format2、items及completed；兼容合法旧items格式。completed是永久去重凭据，不能当缓存清理；`cabinet_broken.json`同步移除256截断并在损坏或悬空符号链接时封闭保护。
- `duel_recovery.json`schema2；PREPARED/ACTIVE/RESTORING/RESTORED/NEEDS_RECONCILIATION。旧无玩家持久收据记录保留核对，不默认恢复为空或删掉。
- 玩家NBT和本模组日志并非跨文件原子；RESTORING重启模糊窗口或新库存保守待核对。LIVE_PROGRESS同时绑定玩家实体identity；死亡重生换实体不能复用旧实体完成步骤来删唯一日志。原局词条/死亡等玩法不跨新局移植。
- SRE余额API可能先改余额后sync异常；准备失败扣款按finally观测实际余额确认，不能将异常等同未扣。离线或退款API失败仅日志保留人工核对，没有持久退款任务，不能把物品恢复日志当作金币退款凭据。
- 原子替换不是fsync级断电保证；写失败不能声称新状态已保存，保留最后持久意图并阻断危险重放。

### 邮件与问卷

世界文件`mail_delivery_intents.json`使用`{version:1,intents:[...]}`；条目保存`payload,digest,state,attempted,reason`。意图/绑定/发布记录判缺失不跟随符号链接，悬空链接读取失败封闭并保留证据，不初始化空存储或原子替换掉链接。payload含`operationId,recipient,gameId,sender,title,content,notBefore,expiresAt,cards[4],lottery,coins,questionnaireId`。键为`western_cowboy:mail:v1:`加长度分隔operationId/recipient的SHA-256；同键参数摘要不同拒绝覆盖，完成凭据不淘汰。

- WAITING_RESPONSE：问卷真实文件中已落盘答案尚未证明，禁止发信；有UUID须精确匹配recipient，旧无UUID才名称回退，不用可变缓存证明。PENDING提升持久后可独立补发，不要求再次填写或问卷继续active；提升前答案文件丢失/损坏保持等待。
- PENDING：意图已保存；attempted必须先于sendOnce落盘。邮箱成功但本地确认失败时仅在有效期内以同键核对，过期不盲重发。
- MAIL_CONFIRMED：邮箱结果已持久，只补K币队列，不再调用邮箱发送；过期也不重复邮箱。
- COMPLETE：邮箱确认且K币已持久入队（或无需币），不代表网站ACK/入账。队列成功但COMPLETE写失败仍复用相同gameId/mailId/coins。
- NEEDS_RECONCILIATION：旧无凭据或过期不确定项，保留证据，不自动sendOnce。

Mailbox和意图不是跨文件原子事务，邮箱去重记录可能过期清理；不得无限重放PENDING。发布记录先于收件投递保存；已发投影保存失败不能污染内存，意图/绑定写后报错先使缓存失效，后续重载磁盘而非覆盖实际已存凭据。游戏C2S当前没有客户端操作ID，重复点击视为不同新操作，后台恢复才复用同意图；本轮不宣称网络包级全幂等。

对外：`publicationSaved`只证明发布记录持久；`sent`是deliverRecord本次遍历true数量，可含既往完成，不是新邮件/领取/网站ACK数。补偿`ok:true,queued:true`可包含待核对，`queued:false`为本地COMPLETE；失败统一E_VALIDATION+message。问卷`submitted`是答案保存，`mailSent`是本地绑定奖励COMPLETE，无绑定或待投递均可false。当前没有公开state/reason查询或专用E_MAIL_EXPIRED错误；NEEDS_RECONCILIATION是本地文件状态。

### 皮肤

Lottery提供者入口独立于网络/生命周期初始化。五项皮肤注册全部在scope中，任何definition/SRE/effects/sounds异常向外传递；失败恢复SRE skinMap、名称→编号、编号→名称及本地available。仅删公开皮肤map不足以撤销编号。固定字段不匹配时在首次写入前失败封闭。

## 4. Validation & Error Matrix

| 条件 | 结果 |
| --- | --- |
| 旧server/client/epoch/generation回调 | 不入队或执行时丢弃，不访问新世界 |
| WS future成功但没有业务ACK | 保留pending；漏ACK周期重试；网站重复只ACK不再次发奖 |
| 队列损坏、schema未知、ACK落盘失败 | 不按空表覆盖、不发布未落盘内存结果 |
| 同业务键不同参数 | 冲突拒绝，不覆盖旧意图/凭据 |
| 外部结算缺/非法settleId | E_VALIDATION，资产API前拒绝 |
| 数值小数/字符串/null/溢出、非法quantity | E_VALIDATION，不截断；只有缺省quantity才为1 |
| 损坏pending历史、悬空ledger/repair链接 | 失败封闭，保留原始证据，不初始化为空 |
| 已提交同键同参数 | duplicate，不再次变更 |
| 未决同键 | E_CONFLICT；写后失败E_RECONCILIATION；不能换ID绕过 |
| 账本IO/损坏 | E_INTERNAL并封闭结算；不自动推断无副作用 |
| K卡无rid/无version/不完整快照 | 仅展示或拒绝，不消费授权 |
| K卡错玩家/过期/乱序/跨世界 | 不授权；有效否定回复一次消费并拒绝动作 |
| 决斗恢复无玩家收据/新库存/模糊窗口 | NEEDS_RECONCILIATION，不盲清当前背包 |
| 提供者后续注册失败 | 整个本提供者回滚、错误外传；恢复失败suppressed并available封闭 |
| 邮件缺operationId、同键参数冲突、附件超上限 | 拒绝，不随机补键、不截断奖励 |
| 答案保存失败 / WAITING_RESPONSE未激活 | 不发奖励；保留门控意图，不能绕过去发信 |
| 邮箱确认写失败、结果不确定且已过期 | NEEDS_RECONCILIATION，不依赖已prune邮箱去重盲重放 |
| 邮箱确认但K币队列失败 | 保留MAIL_CONFIRMED，独立补币，不重复邮箱 |
| 投递已发投影保存失败 | 不声称投影成功，稳定意图防重复附件 |

## 5. Good / Base / Bad Cases

- Good：网站事务提交后丢ACK，模组重发相同业务键，网站只再ACK；模组完成凭据保存后才清pending。问卷答案已保存而邮箱失败时，独立恢复同一意图，不要求重填；邮箱确认后K币失败只补币。
- Base：后端未升级不声明ACK，事件保留，K卡旧回复仍能展示但新动作超时提示升级。
- Bad：把sendText返回或普通send返回true当作业务落账；写后异常clean abort；损坏日志当空表；用旧缓存/数字rid尾部授权；只回滚皮肤颜色表而留下编号；恢复后未确认玩家文件就删除唯一快照。

## 6. Tests Required

全部JavaExec接`check`，完整`./gradlew build --no-daemon`通过后才可生成本轮交付；权限拒绝时不改入口绕过。

- ConnectionScopeSelfTest：旧世界排队入站与发送完成均不执行，主线程拒绝无网络fallback。
- DurableOutboxSelfTest：持久失败、无/漏ACK、重复ACK、重启、确认凭据、旧容量以上不丢、损坏原文件不覆写。
- KcardAuthorizationSelfTest：只展示不授权、完整rid/玩家/version/时效/一次消费、旧缓存出售后拒绝、换世界/断线失效。
- SettlementLedgerFailureSelfTest / SkinTransferFailureSelfTest：真实生产事务/管线故障注入，提交失败不重放、完整before与失败阶段、10001历史去重保留。
- DuelRecoverySelfTest：生产preparePair/recover/finishSession/clearWorldState故障回归，共19场景，含重生实体更换；不以布尔字段测试代替库存/位置/写次数断言。
- SkinProviderTransactionSelfTest：真实Lottery事务配合SRE表替身，第N项/音效/impact失败、成功/失败重放、编号与available完整回滚。
- ResourceGraphSelfTest / RoundIdsSelfTest：资源引用图及同局跨通道ID稳定性。
- MailDeliverySelfTest：生产意图/问卷持久层故障、发送前attempt、邮箱成功确认失败重启、过期prune不重放、MAIL_CONFIRMED独立补币、答案门控/保存失败不发奖、绑定投影失败、损坏与参数冲突、附件上限、无sendOnce不降级。
- `MatchQueueAndCabinetSelfTest`：战绩队列v1兼容、无128截断、`game.matchAck`校验与损坏/悬空链接封闭，拆柜队列无256截断与损坏封闭，以及`compensation.set`非负整数和附件上限校验。
- 实际玩家NBT适配器、Mixin注入、双端HUD、网站事务、24人性能仍需运行验收；普通JavaExec不能替代。

## 7. Wrong vs Correct

```java
// Wrong: future完成不等于数据库提交；重启/丢ACK会永久丢奖。
sendTracked(event, () -> ack(id), null);
```

```java
// Correct: 先持久意图，发送成功不删；只有匹配网站业务ACK才持久确认。
outbox.enqueue(data);
sendTracked(event, null, error -> logForRetry(error));
// handler for authenticated, matching business ACK:
outbox.acknowledge(id);
```

```java
// Wrong: 未知写后失败不能视作无副作用。
try { releaseAsset(); commit(); } catch (Exception e) { abortCleanly(); }
```

```java
// Correct: Transaction在调用API之前保存阶段，写后失败保留核对依据。
tx.execute(() -> {
    tx.mutate("release", () -> releaseAsset());
    tx.commit("done");
    return result;
});
```

```java
// Wrong: 投影失败后生成新ID，或过期任务降级普通发送，可能重复附件。
mailApi.send(recipient, draft);
recordSent();
```

```java
// Correct: 生产恢复复用冻结意图；有效期/答案证明/状态由持久状态机门控。
MailBridge.retry(operationId, recipient);
// MAIL_CONFIRMED 后只补K币队列，不重复发送邮箱。
```

回滚代码不等于回滚数据：不得删除去重键/未确认事件/恢复日志来恢复旧版服务。先停相关业务，保存审计证据再核对。

## 8. Phase 2 事件与客户端验收

- 决斗由 SRE 战斗事件判定。倒计时、不同决斗、局内外玩家之间的枪刀命中应拒绝。同一场决斗开始后，左轮 30 格内、刀 3 格内且视线无遮挡的有效命中只结算一次。目标的 DUEL 免疫在扣费和保存物品前检查。赌徒死亡前先冻结快照，裁决后按实际死亡或换身份结果收尾。塔罗会议、普通会议和避难者快照前恢复竞技场。
- 背包使用 Core 的 PlayerAvatarGridSpec。测试超过一页、18 格边界、冷却遮罩和点击后关闭。监守者商品的冷却提示与服务端判定须一致，其他玩家触发熄灯后立即跟随实际冷却。
- 联合皮肤包验收时检查 K 卡、玥饼、一一刃、一一圣刃、K 护手剑、KG 左轮的首人称和第三人称。开启 FirstPerson 后确认无双重手臂。手臂与外套袖口角度一致，玥饼松手后的动画播完，KG 左轮枪声和闪光各一次。
- 客户端会话重置清除决斗与监守者的局内缓存，K 卡佩戴和展示柜按连接清理。断开本地房间并重连时检查旧回调被丢弃，服务端库存与结算日志保留。
- 仅保留四处原版适配。WardenSpeedMixin 记录外来移速，WardenShriekerRenderMixin 控制尖啸体显示，WardenCameraMixin 驱动出场镜头，YuebingThrownItemMixin 绘制飞行中的玥饼。由牛仔仓维护者复核这四个场景。
