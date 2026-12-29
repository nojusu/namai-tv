// Makes res/drawable/mdi_*.xml from icons.txt. Usage: node icons.mjs <folder of @mdi/js>
import { readFileSync, writeFileSync, readdirSync, unlinkSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
const here = dirname(fileURLToPath(import.meta.url));
const mdi = createRequire(import.meta.url)(resolve(process.argv[2], "commonjs/mdi.js"));
const out = join(here, "../res/drawable");
for (const f of readdirSync(out)) if (f.startsWith("mdi_")) unlinkSync(join(out, f));
let n = 0;
for (const name of new Set(readFileSync(join(here, "icons.txt"), "utf8").split(/\s+/).filter(Boolean))) {
  const path = mdi["mdi" + name.split("-").map((p) => p[0].toUpperCase() + p.slice(1)).join("")];
  if (!path) { console.error("no icon", name); continue; }
  writeFileSync(join(out, `mdi_${name.replaceAll("-", "_")}.xml`),
    `<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24"><path android:fillColor="#ffffffff" android:pathData="${path}"/></vector>\n`);
  n++;
}
console.log(n, "icons");
