#!/usr/bin/env node
// Mirrors @deepseek-ai/dsh and its private scoped dependencies from Azure Artifacts
// into GitHub Release assets that install without credentials.
// Auth comes from NPM_CONFIG_USERCONFIG (temporary .npmrc written by publish-engine.yml).
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdirSync, readFileSync, readdirSync, renameSync, rmSync, writeFileSync, copyFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const env = (name, fallback) => {
  const value = process.env[name] ?? fallback
  if (!value) throw new Error(`Missing env ${name}`)
  return value
}

const PKG = env('PKG', '@deepseek-ai/dsh')
const SCOPE = env('SCOPE', '@deepseek-ai')
const VERSION = env('VERSION')
const TAG = env('TAG', `engine-v${VERSION}`)
const REPO = env('REPO', process.env.GITHUB_REPOSITORY)
const ALLOW_SCRIPTS = env('ALLOW_SCRIPTS', '@deepseek-ai/dsh-subprocess-local,koffi,node-pty,protobufjs')
const NODE_ENGINE = env('NODE_ENGINE', '>=24.22.3')
const PUBLIC_REGISTRY = 'https://registry.npmjs.org/'
const DEP_FIELDS = ['dependencies', 'optionalDependencies', 'peerDependencies']

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const work = join(root, 'work')
const dist = join(root, 'dist')
const isWin = process.platform === 'win32'

function npm(args, options = {}) {
  return execFileSync(isWin ? 'npm.cmd' : 'npm', args, {
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'inherit'],
    shell: isWin,
    ...options,
  }).trim()
}

function npmViewJson(spec, field, extra = []) {
  const out = npm(['view', spec, ...(field ? [field] : []), '--json', ...extra])
  if (!out) return undefined
  const parsed = JSON.parse(out)
  return Array.isArray(parsed) ? parsed.at(-1) : parsed
}

const isPrivate = name => name.startsWith(`${SCOPE}/`)
const assetName = (name, version) => name === PKG ? 'dsh.tgz' : `${name.replace(/^@/, '').replace('/', '-')}-${version}.tgz`
const assetUrl = file => `https://github.com/${REPO}/releases/download/${TAG}/${file}`
const sha256 = file => createHash('sha256').update(readFileSync(file)).digest('hex')

// 1. Resolve the closure of private packages (exact versions).
const resolved = new Map()
const publicDeps = new Map()
const queue = [[PKG, VERSION]]
while (queue.length) {
  const [name, range] = queue.shift()
  const version = npmViewJson(`${name}@${range}`, 'version')
  if (!version) throw new Error(`Cannot resolve ${name}@${range} in the private feed`)
  if (resolved.has(name)) {
    if (resolved.get(name) !== version) throw new Error(`Conflicting versions for ${name}: ${resolved.get(name)} vs ${version}`)
    continue
  }
  resolved.set(name, version)
  const meta = npmViewJson(`${name}@${version}`)
  for (const field of DEP_FIELDS) {
    for (const [dep, depRange] of Object.entries(meta[field] ?? {})) {
      if (isPrivate(dep)) queue.push([dep, depRange])
      else if (field !== 'peerDependencies') publicDeps.set(`${dep}@${depRange}`, [dep, depRange])
    }
  }
}
console.log(`Private packages: ${[...resolved].map(([n, v]) => `${n}@${v}`).join(', ')}`)

// 2. Every non-scoped dependency must exist on the public registry.
for (const [dep, depRange] of publicDeps.values()) {
  try {
    if (!npmViewJson(`${dep}@${depRange}`, 'version', [`--registry=${PUBLIC_REGISTRY}`])) throw new Error('empty')
  } catch {
    throw new Error(`${dep}@${depRange} is not available on ${PUBLIC_REGISTRY}; it would require Azure credentials`)
  }
}
console.log(`Public dependencies verified on npmjs: ${publicDeps.size}`)

// 3. Pack, rewrite private references to Release URLs, repack.
rmSync(work, { recursive: true, force: true })
rmSync(dist, { recursive: true, force: true })
mkdirSync(work, { recursive: true })
mkdirSync(dist, { recursive: true })

const assets = []
for (const [name, version] of resolved) {
  const pkgDir = join(work, name.replace('/', '__'))
  mkdirSync(pkgDir, { recursive: true })
  const packed = JSON.parse(npm(['pack', `${name}@${version}`, '--json', '--pack-destination', pkgDir]))[0].filename
  execFileSync('tar', ['-xzf', packed, '-C', pkgDir], { cwd: pkgDir, stdio: 'inherit' })
  const manifestPath = join(pkgDir, 'package', 'package.json')
  const manifest = JSON.parse(readFileSync(manifestPath, 'utf8'))
  for (const field of DEP_FIELDS) {
    for (const dep of Object.keys(manifest[field] ?? {})) {
      if (isPrivate(dep)) manifest[field][dep] = assetUrl(assetName(dep, resolved.get(dep)))
    }
  }
  delete manifest.publishConfig
  writeFileSync(manifestPath, JSON.stringify(manifest, null, 2) + '\n')

  const repacked = JSON.parse(npm(['pack', '--json', '--ignore-scripts', '--pack-destination', pkgDir], { cwd: join(pkgDir, 'package') }))[0].filename
  const file = assetName(name, version)
  renameSync(join(pkgDir, repacked), join(dist, file))
  assets.push({ name, version, file, sha256: sha256(join(dist, file)) })
}

// 4. Installer script, manifest and checksums.
const installer = join(root, 'scripts', 'install-engine.ps1')
copyFileSync(installer, join(dist, 'install-engine.ps1'))

const main = assets.find(asset => asset.name === PKG)
const manifest = {
  schema: 1,
  package: PKG,
  version: resolved.get(PKG),
  bin: 'dsh',
  port: 3080,
  tag: TAG,
  main: { file: main.file, url: assetUrl(main.file), sha256: main.sha256 },
  assets: assets.filter(asset => asset !== main).map(({ name, version, file, sha256: hash }) => ({ name, version, file, url: assetUrl(file), sha256: hash })),
  allowScripts: ALLOW_SCRIPTS,
  engines: { node: NODE_ENGINE },
  publishedAt: new Date().toISOString(),
}
writeFileSync(join(dist, 'engine-manifest.json'), JSON.stringify(manifest, null, 2) + '\n')

const sums = readdirSync(dist).filter(file => file !== 'SHA256SUMS').sort()
  .map(file => `${sha256(join(dist, file))}  ${file}`).join('\n') + '\n'
writeFileSync(join(dist, 'SHA256SUMS'), sums)

console.log(`Mirror ready in ${dist}:\n${sums}`)
