// Makes app/src/main/assets/adguard/scriptlets.json, which maps the name of each of AdGuard's
// scriptlets to its code, so that the app can put just those that a page needs into it.
//   npm i --no-save esbuild @adguard/scriptlets && node tools/adguard-scriptlets.mjs
import { copyFileSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const require = createRequire(join(process.cwd(), "x.js"));
const entry = join(process.cwd(), "node_modules/@adguard/scriptlets/dist/scriptlets/index.js");
const { transform } = require("esbuild");
const { scriptlets } = await import(pathToFileURL(entry).href);
const names = [...readFileSync(entry, "utf8").split("scriptletsMap = {").pop().matchAll(/^ {2}"?([\w.-]+)"?: \w+,?$/gm)]
  .map((match) => match[1]).filter((name) => !/^(ubo|abp)-|\.js$/.test(name));
const out = {};
for (const name of names) {
  const { code } = await transform(`x=${scriptlets.getScriptletFunction(name)}`, { minify: true, target: "chrome83" });
  out[name] = code.trim().replace(/^x=/, "").replace(/;$/, "");
}
const folder = join(dirname(fileURLToPath(import.meta.url)), "../app/src/main/assets/adguard");
mkdirSync(folder, { recursive: true });
writeFileSync(join(folder, "scriptlets.json"), JSON.stringify(out));
copyFileSync(join(process.cwd(), "node_modules/@adguard/scriptlets/LICENSE"), join(folder, "LICENSE.txt"));
console.log(names.length, "scriptlets");
