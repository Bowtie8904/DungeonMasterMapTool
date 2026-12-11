// Wraps line ranges (1-based, inclusive; each a whole statement or bare block) in `super::split(|| { ... });`,
// so each becomes its own never-inlined function. Applied bottom-up so line numbers stay valid.
const fs = require('fs');
const [file, ...ranges] = process.argv.slice(2);
const eol = fs.readFileSync(file, 'utf8').includes('\r\n') ? '\r\n' : '\n';
const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
const parsed = ranges.map(r => r.split('-').map(Number)).sort((a, b) => b[0] - a[0]);
for (const [s, e] of parsed) {
  const indent = lines[s - 1].match(/^\s*/)[0];
  lines.splice(e, 0, `${indent}});`);
  lines.splice(s - 1, 0, `${indent}super::split(|| {`);
}
fs.writeFileSync(file, lines.join(eol));
console.log(`${file}: wrapped ${parsed.length} ranges`);
