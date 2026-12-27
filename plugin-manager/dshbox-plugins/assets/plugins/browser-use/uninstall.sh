#!/usr/bin/env bash
set -euo pipefail

PROFILE_ARG="${1:-}"
if [ -z "$PROFILE_ARG" ]; then
  echo "Browser adapter: profile directory is unavailable" >&2
  exit 1
fi
if [ ! -e "$PROFILE_ARG" ] && [ ! -L "$PROFILE_ARG" ]; then
  echo "Browser adapter: no profile exists; nothing to remove"
  exit 0
fi
if [ ! -d "$PROFILE_ARG" ] || [ -L "$PROFILE_ARG" ]; then
  echo "Browser adapter: profile directory is unavailable or is a symbolic link" >&2
  exit 1
fi
PROFILE="$(cd -- "$PROFILE_ARG" && pwd -P)"
PKG='@local/browser-use'
PKG_DIR="$PROFILE/node_modules/@local/browser-use"
PKGJSON="$PROFILE/package.json"
STAGE_ROOT="$(cd -- "$(dirname -- "$0")" && pwd -P 2>/dev/null || true)"
SRC="${STAGE_ROOT:+$STAGE_ROOT/plugin}"
BACKUP="$PROFILE/node_modules/@local/.browser-use-uninstall-backup.$$"
JSON_BACKUP="$PROFILE/.browser-use-package-json.$$"
MOVED=0
COMMITTED=0
REGISTRATION_ONLY=0
LINK_ONLY=0

fail() { echo "Browser adapter: $*" >&2; exit 1; }
if [ ! -e "$PKGJSON" ] && [ ! -L "$PKGJSON" ] && [ ! -e "$PKG_DIR" ] && [ ! -L "$PKG_DIR" ]; then
  echo "Browser adapter: profile has no registration or adapter; nothing to remove"
  exit 0
fi
[ -s "$PKGJSON" ] && [ ! -L "$PKGJSON" ] || fail "profile package.json is missing or not a regular file"
[ ! -L "$PROFILE/node_modules" ] && [ ! -L "$PROFILE/node_modules/@local" ] || fail "the node_modules/@local path contains a symbolic link"

NODE="$(command -v node || true)"
[ -n "$NODE" ] || fail "Node.js is unavailable"
if "$NODE" - "$PKGJSON" "$PKG_DIR" "$PKG" "$SRC" <<'NODE'
const fs = require('node:fs')
const path = require('node:path')
const [manifestPath, packageDir, packageName, srcDir] = process.argv.slice(2)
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
// 包目录可能是普通真实目录，也可能是 pnpm isolated linker 留下的符号链接
// （指向暂存源或 node_modules/.pnpm 内的物化副本）。外部指向一律拒绝；
// 指向空处的坏链接不指向任何内容，可安全摘除。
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
const deps = manifest.dependencies
const declared = !!deps && typeof deps === 'object' && !Array.isArray(deps) && deps[packageName] !== undefined
const registered = bundles.includes(packageName) || declared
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
} else if (target.state === 'foreign' || target.state === 'invalid') {
  process.exit(12)
} else if (target.state === 'broken') {
  // 坏链接不指向任何内容：登记在册就按正常流程把它挪走并清登记，没登记就只摘链接本身。
  process.exit(registered ? 20 : 22)
} else {
  // 目录已经不在（被移除，或 pnpm 重建时被清掉）：只清理 manifest 里的登记。
  process.exit(registered ? 21 : 23)
}
NODE
then PREFLIGHT=0; else PREFLIGHT=$?; fi
case "$PREFLIGHT" in
  0) ;;
  10) fail "profile package.json is invalid" ;;
  11) fail "profile package.json has no dsh.profile.bundles list" ;;
  12) fail "the @local/browser-use target is not an owned directory" ;;
  13|14) fail "the @local/browser-use target has no matching ownership record" ;;
  20) ;;
  21) REGISTRATION_ONLY=1 ;;
  22) LINK_ONLY=1 ;;
  23) echo "Browser adapter is not assembled"; exit 0 ;;
  *) fail "profile validation failed" ;;
esac

cleanup() {
  local rc=$?
  trap - EXIT INT TERM
  if [ "$rc" -ne 0 ] && [ "$COMMITTED" -eq 0 ]; then
    if [ -e "$JSON_BACKUP" ]; then mv -- "$JSON_BACKUP" "$PKGJSON" || echo "Browser adapter: package.json backup remains for recovery" >&2; fi
    if [ "$MOVED" -eq 1 ] && { [ -e "$BACKUP" ] || [ -L "$BACKUP" ]; }; then mv -- "$BACKUP" "$PKG_DIR" || echo "Browser adapter: package backup remains for recovery" >&2; fi
    echo "Browser adapter: uninstall failed; previous package state was restored where possible" >&2
  fi
  [ ! -e "$JSON_BACKUP" ] || rm -f -- "$JSON_BACKUP" || true
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

[ ! -e "$BACKUP" ] && [ ! -L "$BACKUP" ] && [ ! -e "$JSON_BACKUP" ] || fail "a Browser adapter transaction residue needs manual review"

if [ "$LINK_ONLY" -eq 1 ]; then
  # 坏链接不指向任何内容，manifest 也没有登记：只摘链接本身，不动 manifest。
  rm -f -- "$PKG_DIR" || fail "the stale @local/browser-use link could not be removed"
  echo "Browser adapter removed"
  exit 0
fi

if [ "$REGISTRATION_ONLY" -eq 1 ]; then
  # 目录已经不在，只把 manifest 里的登记摘掉；不动任何文件。
  cp -p -- "$PKGJSON" "$JSON_BACKUP"
  "$NODE" - "$PKGJSON" "$PKG" <<'NODE'
const fs = require('node:fs')
const path = require('node:path')
const [file, name] = process.argv.slice(2)
const st = fs.statSync(file)
const data = JSON.parse(fs.readFileSync(file, 'utf8'))
const bundles = data?.dsh?.profile?.bundles
if (!Array.isArray(bundles)) process.exit(1)
data.dsh.profile.bundles = bundles.filter((bundle) => bundle !== name)
if (data.dependencies && typeof data.dependencies === 'object') {
  delete data.dependencies[name]
}
const tmp = path.join(path.dirname(file), `.browser-use-package-json.${process.pid}.${Date.now()}`)
try {
  fs.writeFileSync(tmp, JSON.stringify(data, null, 2) + '\n', { flag: 'wx', mode: st.mode })
  fs.renameSync(tmp, file)
} finally {
  try { fs.unlinkSync(tmp) } catch {}
}
NODE
  COMMITTED=1
  rm -f -- "$JSON_BACKUP"
  echo "Browser adapter removed"
  exit 0
fi

cp -p -- "$PKGJSON" "$JSON_BACKUP"
mv -- "$PKG_DIR" "$BACKUP"
MOVED=1
"$NODE" - "$PKGJSON" "$PKG" <<'NODE'
const fs = require('node:fs')
const path = require('node:path')
const [file, name] = process.argv.slice(2)
const st = fs.statSync(file)
const data = JSON.parse(fs.readFileSync(file, 'utf8'))
const bundles = data?.dsh?.profile?.bundles
if (!Array.isArray(bundles)) process.exit(1)
data.dsh.profile.bundles = bundles.filter((bundle) => bundle !== name)
// 同时摘掉依赖声明：装着时 install.sh 写了 dependencies[<pkg>] = file:<暂存目录>。
// 只删目录不摘声明的话，下一次任何 pnpm 安装都会按 manifest 把它重新装回来
// （磁盘上复活、但不在 bundles 所以不加载），与"已卸载"自相矛盾。
if (data.dependencies && typeof data.dependencies === 'object') {
  delete data.dependencies[name]
}
const tmp = path.join(path.dirname(file), `.browser-use-package-json.${process.pid}.${Date.now()}`)
try {
  fs.writeFileSync(tmp, JSON.stringify(data, null, 2) + '\n', { flag: 'wx', mode: st.mode })
  fs.renameSync(tmp, file)
} finally {
  try { fs.unlinkSync(tmp) } catch {}
}
NODE
COMMITTED=1
# 备份可能是坏链接（`rm -rf` 会跟进目标），只摘链接本身。
if [ -L "$BACKUP" ]; then
  rm -f -- "$BACKUP" || echo "Browser adapter: unregistered owned backup remains" >&2
else
  rm -rf -- "$BACKUP" || echo "Browser adapter: unregistered owned backup remains" >&2
fi
MOVED=0
echo "Browser adapter removed"
