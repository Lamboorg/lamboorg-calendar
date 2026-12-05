// Bundles test/*.test.ts with rolldown (ships with Vite) and runs them with node:test.
import { spawnSync } from 'node:child_process'
import { readdirSync, rmSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { rolldown } from 'rolldown'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const outDir = join(root, 'out-test')
rmSync(outDir, { recursive: true, force: true })

const files = readdirSync(join(root, 'test')).filter((f) => f.endsWith('.test.ts'))
const outputs = []
for (const file of files) {
  const bundle = await rolldown({
    input: join(root, 'test', file),
    platform: 'node',
    resolve: { alias: { '@shared': join(root, 'src/shared') } },
    external: [/^node:/, 'electron']
  })
  const out = join(outDir, file.replace(/\.ts$/, '.mjs'))
  await bundle.write({ file: out, format: 'esm' })
  outputs.push(out)
}

const res = spawnSync(process.execPath, ['--test', ...outputs], { stdio: 'inherit' })
process.exit(res.status ?? 1)
