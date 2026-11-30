'use strict'

// Standalone Node test for installGeckoKeyboardFrame(): Gecko-only AppFrame
// height adaptation. No jsdom; minimal DOM + fake visualViewport.
// Verify: node tools/mobile-adapt/client-gecko-frame.test.cjs

const test = require('node:test')
const assert = require('node:assert/strict')
const path = require('node:path')

const CLIENT_JS = path.resolve(__dirname, '..', '..', 'assets', 'plugins', 'dsh-mobile-adapt', 'plugin', 'lib', 'client.js')

function makeEl(tag) {
  const el = {
    tagName: (tag || 'div').toUpperCase(),
    style: {},
    children: [],
    parentNode: null,
    parentElement: null,
    isConnected: true,
    _attrs: {},
    _listeners: {},
    setAttribute(k, v) { this._attrs[k] = String(v) },
    getAttribute(k) { return Object.prototype.hasOwnProperty.call(this._attrs, k) ? this._attrs[k] : null },
    addEventListener(t, f) { (this._listeners[t] = this._listeners[t] || []).push(f) },
    removeEventListener() {},
    appendChild(c) { c.parentNode = this; c.parentElement = this; this.children.push(c); return c },
    contains(node) {
      let n = node
      while (n) {
        if (n === this) return true
        n = n.parentNode
      }
      return false
    },
    closest() { return null },
    querySelector() { return null },
    querySelectorAll() { return [] },
  }
  return el
}

function setup(opts) {
  opts = opts || {}
  const ua = opts.ua || 'Mozilla/5.0 (Android 14; Mobile) Gecko/158.0 Firefox/158.0'
  const store = {
    _m: {},
    getItem(k) { return Object.prototype.hasOwnProperty.call(this._m, k) ? this._m[k] : null },
    setItem(k, v) { this._m[k] = String(v) },
    removeItem(k) { delete this._m[k] },
  }
  const nav = { userAgent: ua, language: 'zh-CN' }
  const vv = {
    height: opts.vvHeight || 800,
    offsetTop: 0,
    _listeners: {},
    addEventListener(t, f) { (this._listeners[t] = this._listeners[t] || []).push(f) },
    removeEventListener() {},
    emit(t) { (this._listeners[t] || []).forEach((f) => f()) },
  }
  const docListeners = {}
  const doc = {
    readyState: 'complete',
    documentElement: makeEl('html'),
    body: makeEl('body'),
    activeElement: makeEl('body'),
    addEventListener(t, f) { (docListeners[t] = docListeners[t] || []).push(f) },
    removeEventListener() {},
    createElement(tag) { return makeEl(tag) },
    getElementById() { return null },
    querySelector() { return null },
    querySelectorAll() { return [] },
  }
  const win = {
    innerHeight: opts.innerHeight || 800,
    visualViewport: vv,
    navigator: nav,
    addEventListener() {},
    removeEventListener() {},
    requestAnimationFrame(f) { f(); return 1 },
    setTimeout(f) { f(); return 1 },
  }
  global.window = win
  global.document = doc
  Object.defineProperty(global, 'navigator', { value: nav, configurable: true, writable: true })
  global.localStorage = store
  global.HTMLElement = function HTMLElement() {}
  global.HTMLElement.prototype = { focus() {} }
  global.MutationObserver = function MutationObserver() { return { observe() {}, disconnect() {} } }
  global.KeyboardEvent = function KeyboardEvent() {}
  global.getComputedStyle = function getComputedStyle() { return { overflowY: 'visible' } }
  return { win, doc, vv }
}

function loadClient(win) {
  let captured = null
  win.__ModuleLoader__ = { load(spec) { captured = spec.factory(function () {}) } }
  delete require.cache[require.resolve(CLIENT_JS)]
  require(CLIENT_JS)
  assert.ok(captured)
  return captured
}

function buildFrame(doc) {
  const frame = makeEl('div')
  frame.setAttribute('class', 'FDk7aW_frame')
  const center = makeEl('div')
  center.setAttribute('class', 'FDk7aW_centerCol')
  const side = makeEl('div')
  side.setAttribute('class', 'TLRkAa_sidebarCol')
  const composer = makeEl('div')
  composer.setAttribute('data-composer-input', '')
  composer.setAttribute('contenteditable', 'true')
  center.appendChild(composer)
  frame.appendChild(center)
  frame.appendChild(side)
  doc.body.appendChild(frame)
  doc.activeElement = composer
  doc.querySelector = (sel) => {
    if (sel.indexOf('centerCol') >= 0) return center
    if (sel.indexOf('sidebarCol') >= 0) return side
    return null
  }
  return { frame, center, side, composer }
}

test('Gecko: keyboard shrinks only AppFrame, restores exactly', () => {
  const { doc, vv } = setup({})
  const exp = loadClient(window)
  const { frame } = buildFrame(doc)
  frame.style.height = '100%'
  frame.style.minHeight = '100vh'
  exp.__test.installGeckoKeyboardFrame(() => true)

  vv.height = 400
  vv.emit('resize')
  assert.equal(frame.style.height, '400px')
  assert.equal(frame.style.minHeight, '0')
  assert.equal(window.__dshGeckoKeyboardFrameActive, true)

  vv.height = 800
  vv.emit('resize')
  assert.equal(frame.style.height, '100%')
  assert.equal(frame.style.minHeight, '100vh')
  assert.equal(window.__dshGeckoKeyboardFrameActive, false)
})

test('Gecko: offsetTop pan keeps composer at visual bottom', () => {
  const { doc, vv } = setup({})
  const exp = loadClient(window)
  const { frame } = buildFrame(doc)
  exp.__test.installGeckoKeyboardFrame(() => true)
  vv.height = 300
  vv.offsetTop = 100
  vv.emit('resize')
  assert.equal(frame.style.height, '400px')
})

test('Gecko: focus outside editable restores frame', () => {
  const { doc, vv } = setup({})
  const exp = loadClient(window)
  const { frame } = buildFrame(doc)
  exp.__test.installGeckoKeyboardFrame(() => true)
  vv.height = 400
  vv.emit('resize')
  doc.activeElement = doc.body
  vv.emit('resize')
  assert.equal(frame.style.height, '')
})

test('System WebView: zero writes', () => {
  const { doc, vv } = setup({ ua: 'Mozilla/5.0 (Linux; Android 14) Chrome/128.0.0.0 Safari/537.36' })
  const exp = loadClient(window)
  const { frame } = buildFrame(doc)
  exp.__test.installGeckoKeyboardFrame(() => true)
  vv.height = 400
  vv.emit('resize')
  assert.equal(frame.style.height, undefined)
  assert.equal(window.__dshGeckoKeyboardFrameActive, undefined)
})

test('Gecko: disabling plugin restores frame while keyboard is up', () => {
  const { doc, vv } = setup({})
  const exp = loadClient(window)
  const { frame } = buildFrame(doc)
  frame.style.height = '100%'
  let enabled = true
  exp.__test.installGeckoKeyboardFrame(() => enabled)
  vv.height = 400
  vv.emit('resize')
  assert.equal(frame.style.height, '400px')
  enabled = false
  vv.emit('resize')
  assert.equal(frame.style.height, '100%')
  assert.equal(window.__dshGeckoKeyboardFrameActive, false)
})

test('Gecko: no frame is a silent no-op', () => {
  const { doc, vv } = setup({})
  const exp = loadClient(window)
  doc.querySelector = () => null
  exp.__test.installGeckoKeyboardFrame(() => true)
  vv.height = 400
  vv.emit('resize')
  assert.equal(window.__dshGeckoKeyboardFrameActive, false)
})
