import { brotliCompressSync, constants, gzipSync } from 'node:zlib'
import { readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { extname, join, resolve } from 'node:path'

const targetExtensions = new Set(['.wasm', '.js', '.mjs', '.css', '.json', '.svg', '.html'])

const rootArg = process.argv[2]
if (!rootArg) {
  console.error('usage: precompress-web.mjs <dist-dir>')
  process.exit(2)
}
const root = resolve(rootArg)
let files = 0

function processDirectory(directory) {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const path = join(directory, entry.name)
    if (entry.isDirectory()) {
      processDirectory(path)
      continue
    }
    if (!entry.isFile() || !targetExtensions.has(extname(entry.name).toLowerCase())) continue
    const original = readFileSync(path)
    const compressed = brotliCompressSync(original, {
      params: { [constants.BROTLI_PARAM_QUALITY]: 11 },
    })
    writeFileSync(`${path}.br`, compressed)
    writeFileSync(`${path}.gz`, gzipSync(original, { level: 9 }))
    files++
  }
}

processDirectory(root)
console.log(`precompressed ${files} web assets in ${root}`)
