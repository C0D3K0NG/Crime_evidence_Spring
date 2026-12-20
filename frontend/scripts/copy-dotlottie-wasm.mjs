// K5 / D-107 (live audit 2026-12-20): LottieLoader's DotLottie renderer is WebAssembly. By default it downloads that
// .wasm from cdn.jsdelivr.net / unpkg.com at runtime, which the Content-Security-Policy (connect-src 'self' + API)
// blocks - and the CSP should not trust two public CDNs for executable code. So every build copies the .wasm that
// ships INSIDE the installed package into public/, and LottieLoader points the renderer at it (setWasmUrl). Copying
// on each build (npm "prebuild", also run by Vercel's `npm run build`) keeps it the exact version the JS expects;
// the copy is gitignored, never committed.
import { copyFileSync, mkdirSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);
const source = join(dirname(require.resolve("@lottiefiles/dotlottie-web/package.json")), "dist", "dotlottie-player.wasm");
const target = join(dirname(fileURLToPath(import.meta.url)), "..", "public", "dotlottie-player.wasm");
mkdirSync(dirname(target), { recursive: true });
copyFileSync(source, target);
console.log(`copied ${source} -> public/dotlottie-player.wasm`);
