'use strict'

const test = require('node:test')
const assert = require('node:assert/strict')
const { safeResponse } = require('../../assets/plugins/browser-use/plugin/lib/client')
const { buildTools } = require('../../assets/plugins/browser-use/plugin/lib/tools')

function pageId(index) {
  return `pg-${index.toString(16).padStart(20, '0')}`
}

function pageData(count, limit) {
  const pages = []
  for (let index = 0; index < count; index++) {
    pages.push({ pageId: pageId(index), title: `Page ${index}`, url: 'https://example.test/', active: index === 0 })
  }
  return { pages, activePageId: pages[0].pageId, limit }
}

function response(data) {
  return {
    version: 1,
    requestId: 'page-limit',
    code: 'OK',
    executed: true,
    sessionGeneration: 4,
    controlGeneration: 9,
    state: 'RUNNING',
    data
  }
}

function accepted(data) {
  return safeResponse(`${JSON.stringify(response(data))}\n`, 'page-limit', 'page', 'list')
}

test('page list accepts a runtime ceiling of 32 with more than four pages', () => {
  const data = pageData(32, 32)
  assert.ok(accepted(data))
})

test('page list rejects more pages than the reported ceiling', () => {
  const data = pageData(6, 5)
  assert.equal(accepted(data), null)
})

test('page list rejects a ceiling outside the accepted bounds', () => {
  assert.equal(accepted(pageData(1, 0)), null)
  assert.equal(accepted(pageData(1, -1)), null)
  assert.equal(accepted(pageData(1, 1.5)), null)
  assert.equal(accepted(pageData(1, 65)), null)
  assert.equal(accepted(pageData(1, '32')), null)
  assert.equal(accepted(pageData(1, Number.MAX_SAFE_INTEGER + 2)), null)
})

test('page list rejects an empty page set', () => {
  const data = pageData(1, 32)
  data.pages = []
  assert.equal(accepted(data), null)
})

test('page list still enforces the active page identity', () => {
  const data = pageData(5, 32)
  assert.ok(accepted(data))

  const unknownActive = pageData(5, 32)
  unknownActive.activePageId = pageId(40)
  assert.equal(accepted(unknownActive), null)

  const twoActive = pageData(5, 32)
  twoActive.pages[1].active = true
  assert.equal(accepted(twoActive), null)

  const noActive = pageData(5, 32)
  noActive.pages[0].active = false
  assert.equal(accepted(noActive), null)
})

test('page list keeps the exact field and URL constraints', () => {
  const extraField = pageData(5, 32)
  extraField.pages[0].favicon = 'https://example.test/favicon.ico'
  assert.equal(accepted(extraField), null)

  const extraTopLevel = pageData(5, 32)
  extraTopLevel.truncated = false
  assert.equal(accepted(extraTopLevel), null)

  const credentialUrl = pageData(5, 32)
  credentialUrl.pages[0].url = 'https://user:secret@example.test/'
  assert.equal(accepted(credentialUrl), null)

  const blankPage = pageData(5, 32)
  blankPage.pages[1].url = 'about:blank'
  assert.ok(accepted(blankPage))
})

test('the browser_page tool description states the runtime page ceiling', () => {
  const tools = buildTools({ defineTool: (tool) => tool })
  const page = tools.find((tool) => tool.name === 'browser_page')
  assert.ok(page)
  assert.match(page.description, /up to 32 Browser pages/)
  assert.doesNotMatch(page.description, /up to four Browser pages/)
})
