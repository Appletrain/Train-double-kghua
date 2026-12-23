// Standalone browser component. Assign the authorized rows from sync-store.mjs to element.rows.
(() => {
  const groups = { vanilla: '原版统计与进度', sre: '列车战绩', lottery: '账户与邮件', matches: '对局记录', extras: '附属模组' }
  const mode = { OFF: '关闭', AUTO: '自动', RELAY: '仅中转', PEER: '仅直连' }
  const status = { offline: '网站连接已断开', waiting: '等待状态', stale: '心跳已过期',
    missing: '状态不可用', OFF: '同步已关闭', SETUP: '检查配置', BUSY: '同步中',
    ERROR: '同步失败', RELAY: '中转完成', PEER: '直连完成', partial: '有异常记录' }
  const style = `
    :host {display:block;color:#183345;font:14px/1.55 system-ui,'Microsoft YaHei',sans-serif}
    * {box-sizing:border-box} .grid {display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,365px),1fr));gap:18px}
    article {background:#fff;border:1px solid #d6e2e6;border-radius:18px;padding:clamp(16px,3vw,26px);box-shadow:0 5px 14px #18334505;min-width:0}
    header,.row {display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap}
    h3 {margin:0;font-size:20px;line-height:1.35;overflow-wrap:anywhere} .id {font:12px/1.8 ui-monospace,monospace;overflow-wrap:anywhere}
    .pill {border-radius:20px;background:#edf2f5;color:#506474;font-size:13px;padding:5px 12px;font-weight:650}
    .pill:before {content:'';display:inline-block;width:7px;height:7px;margin-right:7px;background:currentColor;border-radius:50%;vertical-align:2px}
    .good {color:#006554;background:#dff6ed} .bad {color:#a23420;background:#ffebe6} .busy {color:#225f99;background:#e8f2ff}
    .details {display:flex;gap:14px;flex-wrap:wrap;background:#f3f7f9;padding:13px 14px;border-radius:10px;margin:20px 0 22px}
    .details b {margin-left:6px} .stats {display:grid;grid-template-columns:repeat(4,1fr);margin:17px 0 20px}
    .stats div {text-align:center;border-right:1px solid #e0e9ed} .stats div:last-child {border:0}
    strong {font:600 clamp(18px,3vw,27px)/1.5 ui-monospace,monospace;display:block;color:#183345;overflow-wrap:anywhere}
    .warn {color:#aa5110} .error {color:#b03d2c} .stats,.id,.when,.details,footer,p {color:#556c7b;font-size:13px}
    .when {font-variant-numeric:tabular-nums} footer {padding-top:16px;border-top:1px solid #dfebef;line-height:1.9}
    p {margin:18px 0 22px} .id {font-size:12px} .title {min-width:0}
  `
  function el(tag, text, cls) {
    const node = document.createElement(tag)
    if (text != null) node.textContent = text
    if (cls) node.className = cls
    return node
  }
  function card({ id, name, state, playerSync }) {
    const data = state === 'live' && playerSync?.available ? playerSync : null
    const last = data?.lastExchange
    const finished = ['RELAY', 'PEER'].includes(data?.status)
    const key = state !== 'live' ? state : finished && last?.errors ? 'partial' : data?.status || 'missing'
    const color = ['ERROR', 'SETUP', 'partial', 'stale'].includes(key) ? 'bad'
      : finished ? 'good' : key === 'BUSY' ? 'busy' : ''
    const article = el('article')
    const head = el('header')
    const title = el('div', null, 'title')
    title.append(el('h3', name || id), el('div', id, 'id'))
    head.append(title, el('span', status[key] || status.missing, 'pill ' + color))
    article.append(head)
    if (!data) {
      article.append(el('p', state === 'stale' ? '最近一次心跳已过期，等待新的同步状态。' : '暂时无法获取这台服务器的同步状态。'))
      return article
    }
    const bar = el('div', null, 'details')
    for (const [label, value] of [['模式', mode[data.mode]], ['间隔', data.intervalSeconds + ' 秒']]) {
      const detail = el('span', label)
      detail.append(el('b', value))
      bar.append(detail)
    }
    article.append(bar)
    if (last) {
      const line = el('div', null, 'row')
      line.append(el('b', '上次完成 · ' + (last.route === 'PEER' ? '直连' : '中转')),
        el('span', new Date(last.completedAtEpochMs).toLocaleString('zh-CN', { hour12: false }), 'when'))
      const stats = el('div', null, 'stats')
      for (const [field, label, cls] of [['uploaded', '中转上传'], ['applied', '本服更新'], ['deferred', '暂缓', 'warn'], ['errors', '异常', 'error']]) {
        const cell = el('div')
        cell.append(el('strong', last[field], last[field] ? cls : ''), el('span', label))
        stats.append(cell)
      }
      article.append(line, stats)
    } else article.append(el('p', data.status === 'OFF' ? '此服已暂停同步。' : '当前配置下暂无已完成的同步。'))
    const enabled = Object.keys(groups).filter(k => data.groups[k]).map(k => groups[k])
    article.append(el('footer', '已选分组　' + (enabled.join(' · ') || '无')))
    return article
  }
  class PlayerSyncPanel extends HTMLElement {
    constructor() {
      super()
      this.attachShadow({ mode: 'open' })
      this.grid = el('div', null, 'grid')
      this.shadowRoot.append(el('style', style), this.grid)
    }
    set rows(servers) {
      this.grid.replaceChildren(...(servers.length ? servers.map(card) : [el('p', '暂无可显示的服务器。')]))
    }
  }
  customElements.define('player-sync-panel', PlayerSyncPanel)
})()
