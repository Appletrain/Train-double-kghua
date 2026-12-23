# KG 网站接入双服同步

每台专服的 Western Cowboy 通过 Core 2.7 的只读接口读取本服状态。网站复用已有 WebBridge 连接，按经过认证的 server_id 展示各服结果。同步仍由 Core 和中转或对端完成。网页不需要同步证书、地址或 WebBridge 令牌。

## 部署与兼容

1. 两服和客户端使用同批次的 Core、Lottery、Western Cowboy 主包。按部署包中的 docker/player-sync/README.md 配置同步。网站连接与中转相互独立。
2. 在每台服的 config/npcai-server.json 中将 web_bridge.enabled 设为布尔 true，url 填 KG 后端实际的 wss 地址，token 由本机配置并与后端一致。两服必须有不同的 server_id，例如 server-a 和 server-b，server_name 用于区分展示。重启两服。不要把网页首页地址当作 WebSocket 地址。
3. 后端沿用原有认证，在已授权该 server_id 的连接上检查 hello.caps 是否含 playerSync.status。将这一项追加到原有 hello_ok.caps，保留原有奖励确认能力。KG 随即上报首帧，随后每 200 tick 上报一次。未协商时保留旧心跳。用唯一连接绑定来源，拒绝同名冒用。不要把浏览器直接连到模组通道。
4. 把 sync-store.mjs 引入网站后端，把 sync-panel.js 放到网站静态目录。preview.html 只用模拟数据，放在组件同一目录即可打开预览。用 Node 22 运行测试命令 node --test sync-store.test.mjs。

## 网站后端

下面是 Node 单进程用法。将事件接到网站现有的消息分发器，在 WebBridge 认证后、发出 hello_ok 前注册。多进程部署需要把查询路由到拥有相应连接的进程，或共享按连接代次隔离的状态。serverId 使用网站认证后绑定的值。

```js
import { capability, createSyncStore } from './sync-store.mjs'
const store = createSyncStore()

function attachSync(serverId, hello, helloOk, socket) {
  const session = store.connect(serverId)
  socket.once('close', session.close)
  if (hello.caps?.includes(capability)) {
    helloOk.caps = [...new Set([...(helloOk.caps ?? []), capability])]
  }
  // 在现有分发器收到解析后的 heartbeat 时调用返回的函数。
  return heartbeat => session.update(heartbeat.playerSync)
}

// 在现有网站的已授权服务器列表接口中调用，只传入当前访问者可见的 [{ id, name }]。
function syncRows(visibleServers) {
  return store.rows(visibleServers)
}
```

组件只需要 syncRows 的结果。旧连接迟到的消息和关闭事件会被忽略。收到新心跳时替换整份状态，缺失或格式异常显示不可用。连接中断立即清除，默认 35 秒无更新显示过期。刷新页面数据时重新调用 rows，确保无新消息时也能更新连接状态。网页轮询时将列表接口设为不缓存。

## 网站前端

将以下组件放入现有服务器列表页。例子里的路径由 KG 网站挂载，返回上面的数组。若页面已有刷新机制，可在每次更新时直接给 rows 赋值。

```html
<player-sync-panel id="sync"></player-sync-panel>
<script src="/static/sync-panel.js"></script>
<script>
  const panel = document.getElementById('sync')
  async function refresh() {
    if (!panel.isConnected) return
    try {
      const response = await fetch('/api/servers/player-sync', {cache:'no-store', signal:AbortSignal.timeout(8000)})
      if (!response.ok) throw new Error('读取失败')
      panel.rows = await response.json()
    } catch {
      panel.rows = []
    }
    setTimeout(refresh, 10000)
  }
  refresh()
</script>
```

## 消息约定

| 场合 | 状态对象所在位置 |
| --- | --- |
| 连接握手 | hello.caps 与 hello_ok.caps 协商 playerSync.status |
| 定时推送 | heartbeat 顶层的 playerSync |
| 查询服务器详情 | server.info 成功响应的 data.playerSync |
| 仅查询本服同步 | playerSync.status 成功响应的 data |

网站主动查询时，只需在已完成握手的连接上发送以下请求。reqId 由网站生成并与该连接的响应匹配。

```json
{"type":"req","cmd":"playerSync.status","reqId":"sync-1","args":{}}
```

```json
{"type":"resp","reqId":"sync-1","ok":true,"data":{"available":true,"mode":"AUTO","status":"PEER","intervalSeconds":30,"groups":{"vanilla":true,"sre":true,"lottery":true,"matches":true,"extras":true},"lastExchange":{"route":"PEER","completedAtEpochMs":1798007243962,"uploaded":0,"applied":7,"deferred":2,"errors":0}}}
```

- available 为 false 表示当前服务不可用，例如旧 Core、集成服或服务已停止。旧 KG 可能返回 E_UNSUPPORTED 或省略字段。上述情况均应清除旧数据。
- mode 是配置模式 OFF、AUTO、RELAY 或 PEER。status 是当前状态 OFF 关闭、SETUP 配置或启动异常、BUSY 运行中、RELAY 中转完成、PEER 直连完成、ERROR 本轮失败。AUTO 实际走直连也可能是只配置了直连地址。
- groups 是五个配置开关，按顺序对应原版统计和进度、列车战绩、账户卡券邮件、对局记录、附属模组。可用性与具体分组是否开启分开判断。
- lastExchange 仅在当前配置下完成过交换时存在。completedAtEpochMs 为本服完成时的 Unix 毫秒数。正在同步或本轮失败时，仍可显示上次完成时间及计数。重启或保存配置后清空。
- uploaded 是中转上传数，applied 是本服实际应用数，deferred 是暂缓数，errors 是记录处理异常数。单位均为记录。一轮交换完成时仍可能有异常，不能据此认定双服数据完全一致或某玩家可安全换服。网站只显示本服报告，不合并余额、战绩或玩家资产。

## 上线验收

分别连入两台专服，核对网站显示与两服 Mod Menu 的双服同步面板。断开其中一台的 WebBridge，确认另一服仍更新。恢复连接后确认重新握手立即更新。同步控制仍由服内授权面板负责。
