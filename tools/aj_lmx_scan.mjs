// Same detection rule as https://trojan-scanner.ajg0702.us/.
// Reviewed 2026-12-06: File.text().then(text => text.includes("l/M/x"));
// Blob.text() uses the same Web API decoding. No remote JS is executed; no files are uploaded.
import {readFile, readdir, lstat, mkdir, writeFile} from 'node:fs/promises';
import {resolve, dirname} from 'node:path';

async function collect(path) {
  const info = await lstat(path);
  if (info.isSymbolicLink()) return [];
  if (!info.isDirectory()) return path.toLowerCase().endsWith('.jar') ? [path] : [];
  const found = [];
  for (const entry of await readdir(path, {withFileTypes: true})) {
    if (['.git', 'node_modules', '.venv'].includes(entry.name)) continue;
    found.push(...await collect(resolve(path, entry.name)));
  }
  return found;
}

async function main() {
  const args = process.argv.slice(2);
  let report;
  const at = args.indexOf('--json');
  if (at >= 0) {
    if (!args[at + 1]) throw new Error('--json needs a report path');
    report = args[at + 1]; args.splice(at, 2);
  }
  if (!args.length) throw new Error('Usage: node tools/aj_lmx_scan.mjs PATH... [--json REPORT]');
  const paths = [...new Set((await Promise.all(args.map(p => collect(resolve(p))))).flat())].sort();
  if (!paths.length) throw new Error('No JARs found; refusing to report a clean scan');
  const results = [];
  for (const path of paths) {
    const detected = (await new Blob([await readFile(path)]).text()).includes('l/M/x');
    results.push({path, detected});
  }
  const output = {scanner: 'aj-compatible raw File.text() LMX check', website: 'https://trojan-scanner.ajg0702.us/', scanned: paths.length, flagged: results.filter(r => r.detected).length, results};
  if (report) { await mkdir(dirname(resolve(report)), {recursive: true}); await writeFile(report, JSON.stringify(output, null, 2) + '\n'); }
  console.log(JSON.stringify(output));
  if (output.flagged) process.exitCode = 1;
}
main().catch(error => { console.error(error.message); process.exitCode = 1; });
