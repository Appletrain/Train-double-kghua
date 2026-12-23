import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createSyncStore } from './sync-store.mjs'

const servers = [{ id: 'a' }, { id: 'b' }]
const status = { available: true, mode: 'AUTO', status: 'PEER', intervalSeconds: 30,
  groups: { vanilla: true, sre: true, lottery: true, matches: true, extras: true },
  lastExchange: { route: 'PEER', completedAtEpochMs: 1000000000000, uploaded: 0, applied: 2, deferred: 1, errors: 0 } }

test('reconnect, stale timer and disconnect are scoped to the authenticated server', () => {
  let time = 0
  const store = createSyncStore({ now: () => time })
  const old = store.connect('a')
  old.update(status)
  const a = store.connect('a')
  const b = store.connect('b')
  old.update(status)
  old.close()
  assert.equal(store.rows(servers)[0].state, 'waiting')
  a.update({ ...status, players: ['private'], groups: { ...status.groups, node: 'private' } })
  assert.deepEqual(store.rows(servers)[0].playerSync, status)
  time += 35000
  b.update(status)
  assert.deepEqual(store.rows(servers).map(s => s.state), ['stale', 'live'])
  assert.equal(store.rows(servers)[0].playerSync, null)
  a.close()
  assert.deepEqual(store.rows(servers).map(s => s.state), ['offline', 'live'])
})

test('an incomplete result cannot keep an earlier successful result on screen', () => {
  const store = createSyncStore()
  const a = store.connect('a')
  a.update(status)
  for (const invalid of [null, { available: false }, { ...status, lastExchange: undefined },
    { ...status, lastExchange: { ...status.lastExchange, applied: -1 } }]) {
    a.update(invalid)
    assert.deepEqual(store.rows(servers)[0].playerSync, { available: false })
  }
})
