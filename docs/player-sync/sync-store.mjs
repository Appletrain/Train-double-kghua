// Attach only after the website has authenticated a game server and accepted its unique server_id.
export const capability = 'playerSync.status'
const groupKeys = ['vanilla', 'sre', 'lottery', 'matches', 'extras']
const modes = ['OFF', 'AUTO', 'RELAY', 'PEER']
const states = ['OFF', 'BUSY', 'SETUP', 'ERROR', 'RELAY', 'PEER']
const counters = ['uploaded', 'applied', 'deferred', 'errors']
const natural = n => Number.isSafeInteger(n) && n >= 0

// Only the allowlisted projection leaves the website backend. Never forward a raw frame.
function project(data) {
  const unavailable = { available: false }
  if (data?.available !== true || !modes.includes(data.mode) || !states.includes(data.status)
    || !natural(data.intervalSeconds) || data.intervalSeconds < 5 || data.intervalSeconds > 3600
    || !groupKeys.every(key => typeof data.groups?.[key] === 'boolean')) return unavailable
  const { mode, status, intervalSeconds, groups, lastExchange: last } = data
  const view = { available: true, mode, status, intervalSeconds,
    groups: Object.fromEntries(groupKeys.map(key => [key, groups[key]])) }
  if (last != null) {
    if (!['RELAY', 'PEER'].includes(last.route) || !natural(last.completedAtEpochMs)
      || last.completedAtEpochMs > 8640000000000000 || !counters.every(key => natural(last[key]))) return unavailable
    const { route, completedAtEpochMs, uploaded, applied, deferred, errors } = last
    view.lastExchange = { route, completedAtEpochMs, uploaded, applied, deferred, errors }
  }
  if (['RELAY', 'PEER'].includes(status) && last?.route !== status) return unavailable
  return view
}

export function createSyncStore({ ttlMs = 35000, now = Date.now } = {}) {
  const current = new Map()
  return {
    connect(serverId) {
      if (typeof serverId !== 'string' || !serverId.trim()) throw new TypeError('Missing server_id')
      const session = {}
      current.set(serverId, session)
      return {
        update(data) {
          if (current.get(serverId) !== session) return
          session.view = project(data)
          session.at = now()
        },
        close() {
          if (current.get(serverId) === session) current.delete(serverId)
        }
      }
    },
    // Pass the website's authorized server list, including disconnected servers.
    rows(servers) {
      const time = now()
      return servers.map(({ id, name }) => {
        const session = current.get(id)
        const state = !session ? 'offline' : !session.view ? 'waiting'
          : time - session.at >= ttlMs ? 'stale' : 'live'
        return { id, name, state, playerSync: state === 'live' ? session.view : null }
      })
    }
  }
}
