'use strict'

const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const os = require('node:os')
const path = require('node:path')
const { spawnSync } = require('node:child_process')

const adapterRoot = path.resolve(__dirname, '../../assets/plugins/browser-use')
const bash = process.env.BROWSER_TEST_BASH || 'bash'

function profile(t, manifest = { name: 'fixture', dsh: { profile: { bundles: ['@local/keep'] }, metadata: { keep: true } } }) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'dsh-browser-adapter-'))
  t.after(() => fs.rmSync(root, { recursive: true, force: true }))
  fs.writeFileSync(path.join(root, 'package.json'), `${JSON.stringify(manifest, null, 2)}\n`)
  return root
}

function runScript(name, profilePath, env = process.env) {
  return spawnSync(bash, [path.join(adapterRoot, name), profilePath], { encoding: 'utf8', windowsHide: true, env })
}

function runScriptAt(root, name, profilePath, env = process.env) {
  return spawnSync(bash, [path.join(root, name), profilePath], { encoding: 'utf8', windowsHide: true, env })
}

function readJson(file) {
  return JSON.parse(fs.readFileSync(file, 'utf8'))
}

/** 复制适配器资产，避免符号链接测试修改仓库中的真实源目录。 */
function stagedAdapter(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'dsh-browser-adapter-src-'))
  t.after(() => fs.rmSync(root, { recursive: true, force: true }))
  fs.cpSync(adapterRoot, root, { recursive: true })
  return root
}

test('explicit disable before profile creation is successful without creating profile data', (t) => {
  const parent = fs.mkdtempSync(path.join(os.tmpdir(), 'browser-empty-profile-'))
  t.after(() => fs.rmSync(parent, { recursive: true, force: true }))
  const missing = path.join(parent, 'not-created')
  const result = runScript('uninstall.sh', missing)
  assert.equal(result.status, 0, result.stderr)
  assert.equal(fs.existsSync(missing), false)
  const empty = path.join(parent, 'empty')
  fs.mkdirSync(empty)
  const emptyResult = runScript('uninstall.sh', empty)
  assert.equal(emptyResult.status, 0, emptyResult.stderr)
  assert.deepEqual(fs.readdirSync(empty), [])
})

function linkMarkerOrSkip(t, markerPath, targetPath) {
  try { fs.symlinkSync(targetPath, markerPath) } catch (error) {
    if (['EPERM', 'EACCES', 'ENOTSUP'].includes(error.code)) {
      t.skip(`symlink creation is unavailable: ${error.code}`)
      return false
    }
    throw error
  }
  return true
}

/**
 * 目录符号链接（Windows 使用 junction，无需管理员权限）。
 *
 * pnpm 的 isolated linker 会把 `node_modules/@local/<包>` 指向
 * `node_modules/.pnpm/...` 中的物化副本，所有权判定需识别该结构。
 */
function linkDirOrSkip(t, targetPath, linkPath) {
  try {
    fs.symlinkSync(path.resolve(targetPath), linkPath, 'junction')
  } catch (error) {
    if (['EPERM', 'EACCES', 'ENOTSUP'].includes(error.code)) {
      t.skip(`directory symlink creation is unavailable: ${error.code}`)
      return false
    }
    throw error
  }
  return true
}

test('install assembles only @local/browser-use and retains unrelated package state', (t) => {
  const root = profile(t)
  const result = runScript('install.sh', root)
  assert.equal(result.status, 0, result.stderr)
  const manifest = readJson(path.join(root, 'package.json'))
  assert.deepEqual(manifest.dsh.profile.bundles, ['@local/keep', '@local/browser-use'])
  assert.deepEqual(manifest.dsh.metadata, { keep: true })
  assert.equal(readJson(path.join(root, 'node_modules/@local/browser-use/package.json')).name, '@local/browser-use')
  assert.equal(readJson(path.join(root, 'node_modules/@local/browser-use/browser-use-install.json')).package, '@local/browser-use')
})

test('install keeps the non-hidden ownership marker and creates no hidden one', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const installed = path.join(root, 'node_modules/@local/browser-use')
  const marker = readJson(path.join(installed, 'browser-use-install.json'))
  assert.equal(marker.package, '@local/browser-use')
  assert.equal(marker.format, 1)
  assert.equal(
    fs.existsSync(path.join(installed, '.browser-use-install.json')),
    false,
    '隐藏标记不再生成（它会被 pnpm 物化丢掉）',
  )
})

test('upgrade refreshes the owned package without duplicating registration or changing siblings', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const sibling = path.join(root, 'node_modules/@local/keep')
  fs.mkdirSync(sibling, { recursive: true })
  fs.writeFileSync(path.join(sibling, 'sentinel'), 'preserve')
  const manifestBefore = readJson(path.join(root, 'package.json'))
  const result = runScript('install.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.deepEqual(readJson(path.join(root, 'package.json')).dsh.profile.bundles, ['@local/keep', '@local/browser-use'])
  assert.deepEqual(readJson(path.join(root, 'package.json')).dsh.metadata, manifestBefore.dsh.metadata)
  assert.equal(fs.readFileSync(path.join(sibling, 'sentinel'), 'utf8'), 'preserve')
})

test('install migrates only an owned legacy Browser package and its bundle entry', (t) => {
  const root = profile(t, { name: 'fixture', dsh: { profile: { bundles: ['@local/keep', '@local/browser'] }, metadata: { keep: true } } })
  const legacy = path.join(root, 'node_modules/@local/browser')
  fs.mkdirSync(legacy, { recursive: true })
  fs.writeFileSync(path.join(legacy, '.browser-install.json'), JSON.stringify({ package: '@local/browser', format: 1 }))
  fs.writeFileSync(path.join(legacy, 'owned-file'), 'legacy adapter')
  const result = runScript('install.sh', root)
  assert.equal(result.status, 0, result.stderr)
  const manifest = readJson(path.join(root, 'package.json'))
  assert.deepEqual(manifest.dsh.profile.bundles, ['@local/keep', '@local/browser-use'])
  assert.deepEqual(manifest.dsh.metadata, { keep: true })
  assert.equal(fs.existsSync(legacy), false)
  assert.equal(readJson(path.join(root, 'node_modules/@local/browser-use/browser-use-install.json')).package, '@local/browser-use')
})

test('install refuses an unowned legacy Browser registration without changing it', (t) => {
  const root = profile(t, { name: 'fixture', dsh: { profile: { bundles: ['@local/keep', '@local/browser'] } } })
  const legacy = path.join(root, 'node_modules/@local/browser')
  fs.mkdirSync(legacy, { recursive: true })
  fs.writeFileSync(path.join(legacy, '.browser-install.json'), JSON.stringify({ package: '@local/foreign', format: 1 }))
  fs.writeFileSync(path.join(legacy, 'keep'), 'untouched')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /legacy Browser package is not owned/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(legacy, 'keep'), 'utf8'), 'untouched')
  assert.equal(fs.existsSync(path.join(root, 'node_modules/@local/browser-use')), false)
})

test('install refuses a registered legacy Browser entry whose package is missing', (t) => {
  const root = profile(t, { name: 'fixture', dsh: { profile: { bundles: ['@local/keep', '@local/browser'] } } })
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /legacy Browser bundle has no package directory/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.existsSync(path.join(root, 'node_modules/@local/browser-use')), false)
})

test('failed new package publication restores the owned legacy package and profile', (t) => {
  const root = profile(t, { name: 'fixture', dsh: { profile: { bundles: ['@local/keep', '@local/browser'] }, metadata: { keep: true } } })
  const legacy = path.join(root, 'node_modules/@local/browser')
  fs.mkdirSync(legacy, { recursive: true })
  fs.writeFileSync(path.join(legacy, '.browser-install.json'), JSON.stringify({ package: '@local/browser', format: 1 }))
  fs.writeFileSync(path.join(legacy, 'owned-file'), 'legacy adapter')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const shimDir = fs.mkdtempSync(path.join(os.tmpdir(), 'dsh-browser-node-shim-'))
  t.after(() => fs.rmSync(shimDir, { recursive: true, force: true }))
  const countFile = path.join(shimDir, 'node-count')
  const realNode = process.execPath.replace(/^([A-Za-z]):/, (_, drive) => `/${drive.toLowerCase()}`).replaceAll('\\', '/')
  const nodeShim = path.join(shimDir, 'node')
  fs.writeFileSync(nodeShim, `#!/usr/bin/env bash\ncount=0\n[ ! -f '${countFile}' ] || count=$(cat '${countFile}')\ncount=$((count + 1))\nprintf '%s' "$count" > '${countFile}'\n[ "$count" -ne 7 ] || exit 91\nexec '${realNode}' "$@"\n`)
  fs.chmodSync(nodeShim, 0o755)
  const env = { ...process.env, PATH: `${shimDir}${path.delimiter}${process.env.PATH || ''}` }
  const result = runScript('install.sh', root, env)
  assert.notEqual(result.status, 0)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(legacy, 'owned-file'), 'utf8'), 'legacy adapter')
  assert.deepEqual(fs.readdirSync(path.join(root, 'node_modules/@local')), ['browser'])
})

test('uninstall removes only its owned bundle and keeps unrelated profile values', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const result = runScript('uninstall.sh', root)
  assert.equal(result.status, 0, result.stderr)
  const manifest = readJson(path.join(root, 'package.json'))
  assert.deepEqual(manifest.dsh.profile.bundles, ['@local/keep'])
  assert.deepEqual(manifest.dsh.metadata, { keep: true })
  assert.equal(fs.existsSync(path.join(root, 'node_modules/@local/browser-use')), false)
})

test('installer refuses unowned collision without modifying profile or target', (t) => {
  const root = profile(t)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(target, { recursive: true })
  fs.writeFileSync(path.join(target, 'keep'), 'untouched')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, 'keep'), 'utf8'), 'untouched')
})

test('installer refuses a symlink ownership marker even when its target claims ownership', (t) => {
  const root = profile(t)
  const target = path.join(root, 'node_modules/@local/browser-use')
  const outside = path.join(root, 'outside-owner.json')
  fs.mkdirSync(target, { recursive: true })
  fs.writeFileSync(outside, JSON.stringify({ package: '@local/browser-use', format: 1 }))
  if (!linkMarkerOrSkip(t, path.join(target, 'browser-use-install.json'), outside)) return
  fs.writeFileSync(path.join(target, 'keep'), 'untouched')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, 'keep'), 'utf8'), 'untouched')
  assert.equal(fs.lstatSync(path.join(target, 'browser-use-install.json')).isSymbolicLink(), true)
})

test('installer refuses an ownership marker owned by another package', (t) => {
  const root = profile(t)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(target, { recursive: true })
  fs.writeFileSync(path.join(target, 'browser-use-install.json'), JSON.stringify({ package: '@local/foreign', format: 1 }))
  fs.writeFileSync(path.join(target, 'keep'), 'untouched')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, 'keep'), 'utf8'), 'untouched')
})

test('installer refuses an ownership marker with an unsupported format', (t) => {
  const root = profile(t)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(target, { recursive: true })
  fs.writeFileSync(path.join(target, 'browser-use-install.json'), JSON.stringify({ package: '@local/browser-use', format: 2 }))
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.existsSync(path.join(target, 'package.json')), false)
})

test('installer refuses a missing marker when the identity fallback does not hold', (t) => {
  const root = profile(t)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(target, { recursive: true })
  fs.writeFileSync(path.join(target, 'package.json'), JSON.stringify({ name: '@local/browser-use' }))
  fs.writeFileSync(path.join(target, 'keep'), 'untouched')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, 'keep'), 'utf8'), 'untouched')
})

test('installer repairs a package whose marker vanished but whose identity still matches', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  const result = runScript('install.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.equal(readJson(path.join(target, 'browser-use-install.json')).package, '@local/browser-use')
})

test('uninstaller repairs a package whose marker vanished but whose identity still matches', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  const result = runScript('uninstall.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.equal(fs.existsSync(target), false)
  assert.deepEqual(readJson(path.join(root, 'package.json')).dsh.profile.bundles, ['@local/keep'])
})

test('installer refuses a markerless package that carries extra files', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.writeFileSync(path.join(target, 'MY-DATA.txt'), 'foreign payload')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, 'MY-DATA.txt'), 'utf8'), 'foreign payload')
})

test('uninstaller refuses a markerless package that carries extra files', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.writeFileSync(path.join(target, 'MY-DATA.txt'), 'foreign payload')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, 'MY-DATA.txt'), 'utf8'), 'foreign payload')
  assert.equal(fs.existsSync(path.join(target, 'package.json')), true)
})

test('installer refuses a markerless package that is missing a source file', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.unlinkSync(path.join(target, 'cordis.patch.yml'))
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.existsSync(path.join(target, 'cordis.patch.yml')), false)
})

test('installer refuses a markerless package that carries an extra empty directory', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.mkdirSync(path.join(target, 'EMPTY-DIR'))
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.existsSync(path.join(target, 'EMPTY-DIR')), true)
})

test('uninstaller refuses a markerless package that carries an extra empty directory', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.mkdirSync(path.join(target, 'EMPTY-DIR'))
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.existsSync(path.join(target, 'EMPTY-DIR')), true)
  assert.equal(fs.existsSync(path.join(target, 'package.json')), true)
})

test('installer refuses a markerless package that carries an extra hidden file', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.writeFileSync(path.join(target, '.MY-DATA'), 'foreign payload')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, '.MY-DATA'), 'utf8'), 'foreign payload')
})

test('uninstaller refuses a markerless package that carries an extra hidden file', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.writeFileSync(path.join(target, '.MY-DATA'), 'foreign payload')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, '.MY-DATA'), 'utf8'), 'foreign payload')
})

test('installer refuses a markerless package that carries an extra hidden directory', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.mkdirSync(path.join(target, '.evil'))
  fs.writeFileSync(path.join(target, '.evil/payload'), 'foreign payload')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, '.evil/payload'), 'utf8'), 'foreign payload')
})

test('uninstaller refuses a markerless package that carries an extra hidden directory', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  fs.mkdirSync(path.join(target, '.evil'))
  fs.writeFileSync(path.join(target, '.evil/payload'), 'foreign payload')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, '.evil/payload'), 'utf8'), 'foreign payload')
})

test('installer refuses a package directory symlinked outside the profile', (t) => {
  const root = profile(t)
  const outside = fs.mkdtempSync(path.join(os.tmpdir(), 'dsh-browser-outside-'))
  t.after(() => fs.rmSync(outside, { recursive: true, force: true }))
  fs.writeFileSync(path.join(outside, 'browser-use-install.json'), JSON.stringify({ package: '@local/browser-use', format: 1 }))
  fs.writeFileSync(path.join(outside, 'keep'), 'untouched')
  const link = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(path.dirname(link), { recursive: true })
  if (!linkDirOrSkip(t, outside, link)) return
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /owned directory|ownership/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(outside, 'keep'), 'utf8'), 'untouched')
})

test('installer accepts a package directory symlinked into the profile pnpm store', (t) => {
  const root = profile(t)
  const stored = path.join(root, 'node_modules/.pnpm/@local+browser-use@file+src/node_modules/@local/browser-use')
  fs.mkdirSync(stored, { recursive: true })
  fs.writeFileSync(path.join(stored, 'browser-use-install.json'), JSON.stringify({ package: '@local/browser-use', format: 1 }))
  fs.writeFileSync(path.join(stored, 'package.json'), JSON.stringify({ name: '@local/browser-use' }))
  const link = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(path.dirname(link), { recursive: true })
  if (!linkDirOrSkip(t, stored, link)) return
  const result = runScript('install.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.equal(readJson(path.join(root, 'node_modules/@local/browser-use/browser-use-install.json')).package, '@local/browser-use')
})

test('installer accepts a package directory symlinked to the adapter source', (t) => {
  const adapter = stagedAdapter(t)
  const root = profile(t)
  const link = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(path.dirname(link), { recursive: true })
  if (!linkDirOrSkip(t, path.join(adapter, 'plugin'), link)) return
  const result = runScriptAt(adapter, 'install.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.equal(readJson(path.join(root, 'node_modules/@local/browser-use/browser-use-install.json')).package, '@local/browser-use')
})

test('installer replaces a dangling package directory link with the owned package', (t) => {
  const root = profile(t)
  const link = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(path.dirname(link), { recursive: true })
  const missing = path.join(root, 'node_modules/.pnpm/gone/node_modules/@local/browser-use')
  if (!linkDirOrSkip(t, missing, link)) return
  const result = runScript('install.sh', root)
  assert.equal(result.status, 0, result.stderr)
  const installed = path.join(root, 'node_modules/@local/browser-use')
  assert.equal(fs.lstatSync(installed).isSymbolicLink(), false, '坏链接应被真实目录替换')
  assert.equal(readJson(path.join(installed, 'browser-use-install.json')).package, '@local/browser-use')
  const manifest = readJson(path.join(root, 'package.json'))
  assert.deepEqual(manifest.dsh.profile.bundles, ['@local/keep', '@local/browser-use'])
  assert.equal(
    manifest.dependencies?.['@local/browser-use']?.replaceAll('\\', '/'),
    `file:${path.join(adapterRoot, 'plugin').replaceAll('\\', '/')}`,
  )
})

test('uninstaller removes a dangling package directory link and its registration', (t) => {
  const root = profile(t, { name: 'fixture', dsh: { profile: { bundles: ['@local/keep', '@local/browser-use'] } } })
  const link = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(path.dirname(link), { recursive: true })
  const missing = path.join(root, 'node_modules/.pnpm/gone/node_modules/@local/browser-use')
  if (!linkDirOrSkip(t, missing, link)) return
  const manifestPath = path.join(root, 'package.json')
  const manifest = readJson(manifestPath)
  manifest.dependencies = { '@local/browser-use': 'file:/nowhere/plugin' }
  fs.writeFileSync(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`)
  const result = runScript('uninstall.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.equal(fs.existsSync(link), false, '坏链接应被摘掉')
  assert.equal(fs.lstatSync(link, { throwIfNoEntry: false }), undefined)
  const after = readJson(manifestPath)
  assert.deepEqual(after.dsh.profile.bundles, ['@local/keep'])
  assert.equal(after.dependencies?.['@local/browser-use'], undefined)
})

test('uninstaller removes an unregistered dangling package directory link', (t) => {
  const root = profile(t)
  const link = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(path.dirname(link), { recursive: true })
  const missing = path.join(root, 'node_modules/.pnpm/gone/node_modules/@local/browser-use')
  if (!linkDirOrSkip(t, missing, link)) return
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.equal(fs.existsSync(link), false, '坏链接应被摘掉')
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
})

test('installer will not migrate a registered legacy package through a symlink marker', (t) => {
  const root = profile(t, { name: 'fixture', dsh: { profile: { bundles: ['@local/browser'] } } })
  const legacy = path.join(root, 'node_modules/@local/browser')
  const outside = path.join(root, 'outside-legacy-owner.json')
  fs.mkdirSync(legacy, { recursive: true })
  fs.writeFileSync(outside, JSON.stringify({ package: '@local/browser' }))
  if (!linkMarkerOrSkip(t, path.join(legacy, '.browser-install.json'), outside)) return
  fs.writeFileSync(path.join(legacy, 'keep'), 'untouched')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /legacy Browser package is not owned/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(legacy, 'keep'), 'utf8'), 'untouched')
  assert.equal(fs.existsSync(path.join(root, 'node_modules/@local/browser-use')), false)
})

test('installer refuses malformed bundle registration without creating package', (t) => {
  const root = profile(t, { dsh: { profile: { bundles: '@local/keep' } } })
  const result = runScript('install.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /bundles/i)
  assert.equal(fs.existsSync(path.join(root, 'node_modules/@local/browser-use')), false)
})

test('uninstaller refuses an unowned package and preserves both it and the profile', (t) => {
  const root = profile(t)
  const target = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(target, { recursive: true })
  fs.writeFileSync(path.join(target, 'keep'), 'untouched')
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(target, 'keep'), 'utf8'), 'untouched')
})

test('uninstaller refuses a symlink ownership marker without removing the package', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  const outside = path.join(root, 'outside-owner.json')
  fs.writeFileSync(outside, JSON.stringify({ package: '@local/browser-use', format: 1 }))
  fs.unlinkSync(path.join(target, 'browser-use-install.json'))
  if (!linkMarkerOrSkip(t, path.join(target, 'browser-use-install.json'), outside)) return
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /ownership record/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.existsSync(path.join(target, 'package.json')), true)
  assert.equal(fs.lstatSync(path.join(target, 'browser-use-install.json')).isSymbolicLink(), true)
})

test('uninstaller refuses a package directory symlinked outside the profile', (t) => {
  const root = profile(t)
  const outside = fs.mkdtempSync(path.join(os.tmpdir(), 'dsh-browser-outside-'))
  t.after(() => fs.rmSync(outside, { recursive: true, force: true }))
  fs.writeFileSync(path.join(outside, 'browser-use-install.json'), JSON.stringify({ package: '@local/browser-use', format: 1 }))
  fs.writeFileSync(path.join(outside, 'keep'), 'untouched')
  const link = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(path.dirname(link), { recursive: true })
  if (!linkDirOrSkip(t, outside, link)) return
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /owned directory|ownership/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
  assert.equal(fs.readFileSync(path.join(outside, 'keep'), 'utf8'), 'untouched')
})

test('uninstaller removes a package directory symlinked into the profile pnpm store', (t) => {
  const root = profile(t)
  const stored = path.join(root, 'node_modules/.pnpm/@local+browser-use@file+src/node_modules/@local/browser-use')
  fs.mkdirSync(stored, { recursive: true })
  fs.writeFileSync(path.join(stored, 'browser-use-install.json'), JSON.stringify({ package: '@local/browser-use', format: 1 }))
  fs.writeFileSync(path.join(stored, 'package.json'), JSON.stringify({ name: '@local/browser-use' }))
  const link = path.join(root, 'node_modules/@local/browser-use')
  fs.mkdirSync(path.dirname(link), { recursive: true })
  if (!linkDirOrSkip(t, stored, link)) return
  const result = runScript('uninstall.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.equal(fs.existsSync(link), false)
  assert.equal(
    fs.existsSync(path.join(stored, 'package.json')),
    true,
    '只摘链接本身，不动它指向的物化副本',
  )
})

test('uninstaller reports a profile without the adapter as not assembled', (t) => {
  const root = profile(t)
  const before = fs.readFileSync(path.join(root, 'package.json'), 'utf8')
  const result = runScript('uninstall.sh', root)
  assert.equal(result.status, 0, result.stderr)
  assert.match(result.stdout, /not assembled/i)
  assert.equal(fs.readFileSync(path.join(root, 'package.json'), 'utf8'), before)
})

test('uninstaller clears a dangling registration when the package directory is gone', (t) => {
  const root = profile(t, { name: 'fixture', dsh: { profile: { bundles: ['@local/keep', '@local/browser-use'] } } })
  const manifestPath = path.join(root, 'package.json')
  const manifest = readJson(manifestPath)
  manifest.dependencies = { '@local/browser-use': 'file:/nowhere/plugin' }
  fs.writeFileSync(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`)
  const result = runScript('uninstall.sh', root)
  assert.equal(result.status, 0, result.stderr)
  const after = readJson(manifestPath)
  assert.deepEqual(after.dsh.profile.bundles, ['@local/keep'])
  assert.equal(after.dependencies?.['@local/browser-use'], undefined)
  assert.equal(fs.existsSync(path.join(root, 'node_modules/@local/browser-use')), false)
})

test('a pnpm rebuild of the package keeps the adapter installable and removable', (t) => {
  const root = profile(t)
  assert.equal(runScript('install.sh', root).status, 0)
  const target = path.join(root, 'node_modules/@local/browser-use')
  // pnpm 按 `file:` 依赖重新物化：目录内容来自源包，非隐藏标记随之保留。
  fs.rmSync(target, { recursive: true, force: true })
  fs.cpSync(path.join(adapterRoot, 'plugin'), target, { recursive: true })
  const uninstallResult = runScript('uninstall.sh', root)
  assert.equal(uninstallResult.status, 0, uninstallResult.stderr)
  assert.equal(fs.existsSync(target), false)
  assert.deepEqual(readJson(path.join(root, 'package.json')).dsh.profile.bundles, ['@local/keep'])
  const installResult = runScript('install.sh', root)
  assert.equal(installResult.status, 0, installResult.stderr)
  assert.equal(readJson(path.join(target, 'browser-use-install.json')).package, '@local/browser-use')
})

test('pnpm materialization of the file dependency keeps the adapter switch working', (t) => {
  const pnpm = process.env.BROWSER_TEST_PNPM
  if (!pnpm || !fs.existsSync(pnpm)) {
    t.skip('BROWSER_TEST_PNPM is not set to an existing pnpm entry script')
    return
  }
  const root = profile(t)
  const installResult = runScript('install.sh', root)
  assert.equal(installResult.status, 0, installResult.stderr)
  fs.writeFileSync(path.join(root, 'pnpm-workspace.yaml'), 'packages:\n  - .\n')
  const dummy = fs.mkdtempSync(path.join(os.tmpdir(), 'dsh-browser-dummy-'))
  t.after(() => fs.rmSync(dummy, { recursive: true, force: true }))
  fs.writeFileSync(path.join(dummy, 'package.json'), JSON.stringify({ name: 'dummy-plugin', version: '1.0.0' }))
  const pnpmResult = spawnSync(process.execPath, [pnpm, 'add', '-w', `file:${dummy}`], {
    cwd: root,
    encoding: 'utf8',
    windowsHide: true,
  })
  assert.equal(pnpmResult.status, 0, pnpmResult.stderr)
  const target = path.join(root, 'node_modules/@local/browser-use')
  assert.equal(fs.existsSync(path.join(target, 'browser-use-install.json')), true)
  const uninstallResult = runScript('uninstall.sh', root)
  assert.equal(uninstallResult.status, 0, uninstallResult.stderr)
  assert.equal(fs.existsSync(path.join(target, 'browser-use-install.json')), false)
  const installAgain = runScript('install.sh', root)
  assert.equal(installAgain.status, 0, installAgain.stderr)
})
