#!/usr/bin/env bash
set -euo pipefail

PROFILE_ARG="${1:-}"
if [ -z "$PROFILE_ARG" ] || [ ! -d "$PROFILE_ARG" ]; then
  echo "Browser adapter: profile directory is unavailable" >&2
  exit 1
fi
PROFILE="$(cd -- "$PROFILE_ARG" && pwd -P)"
PKG='@local/browser-use'
SRC="$(cd -- "$(dirname -- "$0")" && pwd -P)/plugin"
NM="$PROFILE/node_modules"
LOCAL="$NM/@local"
PKG_DIR="$LOCAL/browser-use"
LEGACY_PKG='@local/browser'
LEGACY_DIR="$LOCAL/browser"
PKGJSON="$PROFILE/package.json"
STAGE="$LOCAL/.browser-use-stage.$$"
BACKUP="$LOCAL/.browser-use-backup.$$"
LEGACY_BACKUP="$LOCAL/.browser-use-legacy-backup.$$"
JSON_BACKUP="$PROFILE/.browser-use-package-json.$$"
PUBLISHED=0
BACKED_UP=0
LEGACY_MOVED=0

fail() { echo "Browser adapter: $*" >&2; exit 1; }

[ -s "$PKGJSON" ] && [ ! -L "$PKGJSON" ] || fail "profile package.json is missing or not a regular file"
[ -d "$SRC" ] || fail "adapter assets are missing"
NODE="$(command -v node || true)"
[ -n "$NODE" ] || fail "Node.js is unavailable"
for file in package.json cordis.patch.yml browser-use-install.json lib/index.js lib/client.js lib/tools.js; do
  [ -s "$SRC/$file" ] || fail "required adapter asset is missing"
done

"$NODE" --check "$SRC/lib/index.js"
"$NODE" --check "$SRC/lib/client.js"
"$NODE" --check "$SRC/lib/tools.js"

if "$NODE" - "$PKGJSON" "$PKG_DIR" "$PKG" "$LEGACY_DIR" "$LEGACY_PKG" "$SRC" <<'NODE'
const fs = require('node:fs')
const path = require('node:path')
const [manifestPath, packageDir, packageName, legacyDir, legacyName, srcDir] = process.argv.slice(2)
function readOwnerNoFollow(file) {
  const noFollow = fs.constants.O_NOFOLLOW
  const before = fs.lstatSync(file)
  if (!before.isFile() || before.isSymbolicLink()) throw new Error('ownership marker is not a regular file')
  if (!Number.isFinite(before.dev) || !Number.isFinite(before.ino)) throw new Error('file identity is unavailable')
  const fd = fs.openSync(file, fs.constants.O_RDONLY | (Number.isInteger(noFollow) ? noFollow : 0))
  try {
    const opened = fs.fstatSync(fd)
    if (!opened.isFile() || opened.dev !== before.dev || opened.ino !== before.ino) throw new Error('ownership marker changed')
    const owner = JSON.parse(fs.readFileSync(fd, 'utf8'))
    const after = fs.lstatSync(file)
    if (!after.isFile() || after.isSymbolicLink() || after.dev !== opened.dev || after.ino !== opened.ino) throw new Error('ownership marker changed')
    return owner
  } finally { fs.closeSync(fd) }
}
function lstatOrNull(file) {
  try { return fs.lstatSync(file) } catch (error) {
    if (error && error.code === 'ENOENT') return null
    throw error
  }
}
// 包目录有四种形态：普通真实目录；pnpm isolated linker 留下的符号链接（指向暂存源
// 或 node_modules/.pnpm 内的物化副本）；指向空处的坏链接；以及不存在。前两种需要
// 验证归属；坏链接不指向任何内容，可直接替换（发布时会被挪进事务备份）。
// 符号链接的指向按 inode 判定：同一目录可能以大小写或 8.3 短名两种写法出现，
// 按路径字符串比较会把合法的 pnpm 布局误判成外部指向。
function sameEntry(left, right) {
  try {
    const a = fs.statSync(left)
    const b = fs.statSync(right)
    return a.dev === b.dev && a.ino === b.ino
  } catch { return false }
}
function isInsideDir(baseDir, targetDir) {
  let current = targetDir
  for (;;) {
    if (sameEntry(baseDir, current)) return true
    const parent = path.dirname(current)
    if (parent === current) return false
    current = parent
  }
}
function inspectPackageDir(dir) {
  const st = lstatOrNull(dir)
  if (!st) return { state: 'absent' }
  if (st.isSymbolicLink()) {
    let resolved
    try { resolved = fs.realpathSync(dir) } catch { return { state: 'broken' } }
    const allowed = sameEntry(srcDir, resolved) ||
      isInsideDir(path.join(path.dirname(manifestPath), 'node_modules', '.pnpm'), resolved)
    return allowed ? { state: 'present', real: resolved } : { state: 'foreign' }
  }
  if (!st.isDirectory()) return { state: 'invalid' }
  try { return { state: 'present', real: fs.realpathSync(dir) } } catch { return { state: 'invalid' } }
}
// 身份兜底：canonical 标记确实缺失时，判断这个目录是不是本插件物化出来的副本。
// 判定用**整棵目录的内容**（源插件目录 vs 目标真实目录：普通文件集合、目录集合与
// 每个文件字节），只比 package.json 的话，package.json 相同但夹带额外文件或目录的
// 外来目录会被误判成自己的。
// 身份校验需要暂存源在场（app 每次开关前都会重新铺设暂存树），源不在就一律拒绝。
// 标记存在但不可用时**不做**兜底。
function collectTree(root, skipFile) {
  const files = new Map()
  const dirs = new Set()
  const walk = (dir, prefix) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const rel = prefix ? prefix + '/' + entry.name : entry.name
      const full = path.join(dir, entry.name)
      if (entry.isSymbolicLink()) throw new Error('symbolic link in package tree')
      if (entry.isDirectory()) {
        dirs.add(rel)
        walk(full, rel)
        continue
      }
      if (!entry.isFile()) throw new Error('special file in package tree')
      if (skipFile(rel)) continue
      files.set(rel, full)
    }
  }
  walk(root, '')
  return { files, dirs }
}
function identityMatches(realDir, manifest, name, source) {
  try {
    if (!source) return false
    const deps = manifest && manifest.dependencies
    if (!deps || typeof deps !== 'object' || Array.isArray(deps)) return false
    if (deps[name] !== 'file:' + source) return false
    // 只忽略根部的那两个所有权标记（当前标记与旧版遗留标记）：正是它们缺失才走到这里。
    // 其余文件与目录（含隐藏的）一律参与比对，多一个空目录或少一个文件都不算同一个包。
    const skip = (rel) => rel === 'browser-use-install.json' || rel === '.browser-use-install.json'
    const src = collectTree(source, skip)
    const dst = collectTree(realDir, skip)
    if (src.files.size !== dst.files.size) return false
    if (src.dirs.size !== dst.dirs.size) return false
    for (const dir of src.dirs) if (!dst.dirs.has(dir)) return false
    for (const [rel, srcPath] of src.files) {
      const dstPath = dst.files.get(rel)
      if (!dstPath) return false
      if (!fs.readFileSync(srcPath).equals(fs.readFileSync(dstPath))) return false
    }
    return true
  } catch { return false }
}
let manifest
try { manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8')) } catch { process.exit(10) }
const bundles = manifest && manifest.dsh && manifest.dsh.profile && manifest.dsh.profile.bundles
if (!Array.isArray(bundles)) process.exit(11)
const target = inspectPackageDir(packageDir)
if (target.state === 'present') {
  // 源包自带的非隐藏所有权标记由 pnpm 物化时原样保留，是唯一权威标记。
  const markerPath = path.join(target.real, 'browser-use-install.json')
  let owner = null
  let missing = false
  try { owner = readOwnerNoFollow(markerPath) } catch { missing = lstatOrNull(markerPath) === null }
  if (owner) {
    if (owner.package !== packageName || owner.format !== 1) process.exit(14)
  } else if (!missing) {
    process.exit(13)
  } else if (!identityMatches(target.real, manifest, packageName, srcDir)) {
    process.exit(13)
  }
} else if (target.state === 'broken') {
  // 坏链接不指向任何内容，不构成所有权问题：发布时它会被挪进事务备份后替换掉。
} else if (target.state !== 'absent') {
  process.exit(12)
}
if (fs.existsSync(legacyDir)) {
  const st = fs.lstatSync(legacyDir)
  if (!st.isDirectory() || st.isSymbolicLink()) process.exit(15)
  let owner
  try { owner = readOwnerNoFollow(legacyDir + '/.browser-install.json') } catch { owner = null }
  if (bundles.includes(legacyName) && (!owner || owner.package !== legacyName)) process.exit(16)
} else if (bundles.includes(legacyName)) {
  process.exit(17)
}
NODE
then PREFLIGHT=0; else PREFLIGHT=$?; fi
case "$PREFLIGHT" in
  0) ;;
  10) fail "profile package.json is invalid" ;;
  11) fail "profile package.json has no dsh.profile.bundles list" ;;
  12) fail "the @local/browser-use target is not an owned directory" ;;
  13|14) fail "the @local/browser-use target has no matching ownership record" ;;
  15) fail "the legacy Browser package path is not a regular directory" ;;
  16) fail "the legacy Browser package is not owned by this adapter" ;;
  17) fail "the legacy Browser bundle has no package directory to verify" ;;
  *) fail "profile validation failed" ;;
esac

MIGRATE_LEGACY=0
if "$NODE" - "$LEGACY_DIR" "$LEGACY_PKG" <<'NODE'
const fs = require('node:fs')
const [legacyDir, legacyName] = process.argv.slice(2)
try {
  const marker = legacyDir + '/.browser-install.json'
  const noFollow = fs.constants.O_NOFOLLOW
  const before = fs.lstatSync(marker)
  if (!before.isFile() || before.isSymbolicLink()) process.exit(1)
  if (!Number.isFinite(before.dev) || !Number.isFinite(before.ino)) process.exit(1)
  const fd = fs.openSync(marker, fs.constants.O_RDONLY | (Number.isInteger(noFollow) ? noFollow : 0))
  let owner
  try {
    const opened = fs.fstatSync(fd)
    if (!opened.isFile() || opened.dev !== before.dev || opened.ino !== before.ino) process.exit(1)
    owner = JSON.parse(fs.readFileSync(fd, 'utf8'))
    const after = fs.lstatSync(marker)
    if (!after.isFile() || after.isSymbolicLink() || after.dev !== opened.dev || after.ino !== opened.ino) process.exit(1)
  } finally { fs.closeSync(fd) }
  if (owner && owner.package === legacyName) process.exit(0)
} catch {}
process.exit(1)
NODE
then MIGRATE_LEGACY=1; fi

if [ -L "$NM" ] || [ -L "$LOCAL" ]; then
  fail "the node_modules/@local path contains a symbolic link"
fi
mkdir -p "$LOCAL"
[ ! -e "$STAGE" ] && [ ! -e "$BACKUP" ] && [ ! -e "$LEGACY_BACKUP" ] && [ ! -e "$JSON_BACKUP" ] || fail "a Browser adapter transaction residue needs manual review"

cleanup() {
  local rc=$?
  trap - EXIT INT TERM
  if [ "$rc" -ne 0 ]; then
    if [ "$PUBLISHED" -eq 1 ]; then rm -rf -- "$PKG_DIR" || true; fi
    if [ "$BACKED_UP" -eq 1 ] && { [ -e "$BACKUP" ] || [ -L "$BACKUP" ]; }; then mv -- "$BACKUP" "$PKG_DIR" || echo "Browser adapter: previous package remains at its transaction backup" >&2; fi
    if [ -e "$JSON_BACKUP" ]; then mv -- "$JSON_BACKUP" "$PKGJSON" || echo "Browser adapter: package.json backup remains for recovery" >&2; fi
    if [ "$LEGACY_MOVED" -eq 1 ] && [ -e "$LEGACY_BACKUP" ]; then mv -- "$LEGACY_BACKUP" "$LEGACY_DIR" || echo "Browser adapter: legacy package remains at its transaction backup" >&2; fi
    echo "Browser adapter: installation failed; previous package state was restored where possible" >&2
  else
    # 备份可能是坏链接（`rm -rf` 会跟进目标），只摘链接本身。
    if [ -L "$BACKUP" ]; then
      rm -f -- "$BACKUP" || echo "Browser adapter: stale owned backup remains" >&2
    else
      [ ! -e "$BACKUP" ] || rm -rf -- "$BACKUP" || echo "Browser adapter: stale owned backup remains" >&2
    fi
    [ ! -e "$LEGACY_BACKUP" ] || rm -rf -- "$LEGACY_BACKUP" || echo "Browser adapter: migrated legacy package backup remains" >&2
    [ ! -e "$JSON_BACKUP" ] || rm -f -- "$JSON_BACKUP" || true
  fi
  [ ! -e "$STAGE" ] || rm -rf -- "$STAGE" || true
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

cp -R -- "$SRC" "$STAGE"
[ -s "$STAGE/package.json" ] && [ -s "$STAGE/cordis.patch.yml" ] && [ -s "$STAGE/browser-use-install.json" ] || fail "staged adapter failed its inventory check"
"$NODE" - "$STAGE/package.json" "$PKG" "$STAGE/browser-use-install.json" <<'NODE'
const fs = require('node:fs')
const [file, expected, markerFile] = process.argv.slice(2)
try {
  const p = JSON.parse(fs.readFileSync(file, 'utf8'))
  if (p.name !== expected || p.dsh?.bundle?.patch !== './cordis.patch.yml') process.exit(1)
} catch { process.exit(1) }
try {
  const st = fs.lstatSync(markerFile)
  if (!st.isFile() || st.isSymbolicLink()) process.exit(1)
  const marker = JSON.parse(fs.readFileSync(markerFile, 'utf8'))
  if (!marker || marker.package !== expected || marker.format !== 1) process.exit(1)
} catch { process.exit(1) }
NODE

cp -p -- "$PKGJSON" "$JSON_BACKUP"
if [ -e "$PKG_DIR" ] || [ -L "$PKG_DIR" ]; then
  mv -- "$PKG_DIR" "$BACKUP"
  BACKED_UP=1
fi
mv -- "$STAGE" "$PKG_DIR"
PUBLISHED=1

if [ "$MIGRATE_LEGACY" -eq 1 ]; then
  mv -- "$LEGACY_DIR" "$LEGACY_BACKUP"
  LEGACY_MOVED=1
fi

"$NODE" - "$PKGJSON" "$PKG" "$LEGACY_PKG" "$SRC" <<'NODE'
const fs = require('node:fs')
const path = require('node:path')
const [file, name, legacyName, src] = process.argv.slice(2)
const st = fs.statSync(file)
const data = JSON.parse(fs.readFileSync(file, 'utf8'))
const bundles = data?.dsh?.profile?.bundles
if (!Array.isArray(bundles)) process.exit(1)
data.dsh.profile.bundles = bundles.filter((bundle) => bundle !== legacyName)
if (!data.dsh.profile.bundles.includes(name)) data.dsh.profile.bundles.push(name)
// 同时声明为依赖：只写 bundles 不足以让 pnpm 认它。pnpm 每次装/删插件都按
// 「manifest + lockfile」重建 node_modules，未声明为依赖的目录属于游离包会被
// 清理；而 bundles 里的条目会被视为模板条目保留，于是启动时解析不到该包
// （cannot resolve profile bundle，侧边栏显示异常/未安装）。
const deps = (data.dependencies ??= {})
const spec = `file:${src}`
if (deps[name] !== spec) deps[name] = spec
const tmp = path.join(path.dirname(file), `.browser-use-package-json.${process.pid}.${Date.now()}`)
try {
  fs.writeFileSync(tmp, JSON.stringify(data, null, 2) + '\n', { flag: 'wx', mode: st.mode })
  fs.renameSync(tmp, file)
} finally {
  try { fs.unlinkSync(tmp) } catch {}
}
NODE

rm -f -- "$JSON_BACKUP"
PUBLISHED=0
BACKED_UP=0
LEGACY_MOVED=0
echo "Browser adapter assembled"
