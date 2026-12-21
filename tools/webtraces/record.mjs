// Web trace recorder: drives the server's compiled web modules (../target/classes/web/js/) through
// scripted scenarios and writes their inputs and outputs as JSON traces into
// shared/src/commonTest/resources/webtraces/, where the shared module's tests replay them against
// the ported Kotlin code (io.siggi.togethertunes.shared.webtraces).
//
// Run with the server's downloaded Node from the app repository's root:
//   ../web/node/node tools/webtraces/record.mjs [module ...]
// or through Gradle: ./gradlew :shared:recordWebTraces (tools/webtraces/record.sh, which also builds
// the server once when its Node isn't there yet). Without arguments every module is recorded.
//
// The compiled modules are rebuilt first (mvn package -DskipTests in ../) when any of them is
// missing or older than its source in ../web/src/. That build only writes the server's ignored
// build output; nothing in ../ is ever edited. Each trace and index.json record the server commit
// (git -C .. rev-parse --short=7 HEAD) and whether ../web/src had uncommitted changes.
//
// "../" is the server repository: TT_SERVER_ROOT when set, else the app repository's parent, else (from a
// git worktree, e.g. .worktrees/<name>/) the parent of the main checkout (tools/lib/server-root.sh).
//
// Recording is deterministic (virtual clocks, seeded random numbers), so rerunning it on the same
// server commit leaves the files unchanged.
import { execFileSync } from "node:child_process";
import { existsSync, mkdirSync, readdirSync, statSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { installGlobals } from "./lib/globals.mjs";
import { formatTrace } from "./lib/trace.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const APP_ROOT = resolve(HERE, "../..");
const SERVER_ROOT = serverRoot();
const WEB_SRC = join(SERVER_ROOT, "web/src");
const WEB_JS = join(SERVER_ROOT, "target/classes/web/js");
const OUT_DIR = join(APP_ROOT, "shared/src/commonTest/resources/webtraces");

/** The recorders, in the order they run. Later steps add `interactions`, `listsort`, `searchdrop`, …. */
const MODULES = ["clocksync", "roomclient", "listensync", "listenplayer", "remote", "soundwindow"];

/** The server repository, found like tools/lib/server-root.sh finds it. */
function serverRoot() {
  const isServer = (d) => existsSync(join(d, "pom.xml")) && existsSync(join(d, "web/src"))
    && existsSync(join(d, "tools/testenv/fixture.mjs"));
  if (process.env.TT_SERVER_ROOT) {
    const d = resolve(process.env.TT_SERVER_ROOT);
    if (!isServer(d)) fail("TT_SERVER_ROOT=" + process.env.TT_SERVER_ROOT + " isn't the TogetherTunes server repository");
    return d;
  }
  const parent = resolve(APP_ROOT, "..");
  if (isServer(parent)) return parent;
  try {
    const common = execFileSync("git", ["-C", APP_ROOT, "rev-parse", "--path-format=absolute", "--git-common-dir"],
      { encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim();
    const d = resolve(common, "../..");
    if (isServer(d)) return d;
  } catch {
    // not a git checkout
  }
  fail("the TogetherTunes server repository isn't next to " + APP_ROOT + " (nor next to its main checkout); set TT_SERVER_ROOT");
}

function log(msg) {
  process.stderr.write("webtraces: " + msg + "\n");
}

function fail(msg) {
  log(msg);
  process.exit(1);
}

/** Whether a compiled module is missing or older than its TypeScript source. */
function staleModules() {
  const stale = [];
  for (const f of readdirSync(WEB_SRC)) {
    if (!f.endsWith(".ts") || f.endsWith(".d.ts")) continue;
    const js = join(WEB_JS, f.replace(/\.ts$/, ".js"));
    if (!existsSync(js) || statSync(js).mtimeMs < statSync(join(WEB_SRC, f)).mtimeMs) stale.push(f);
  }
  return stale;
}

function javaHome() {
  if (process.env.JAVA_HOME) return process.env.JAVA_HOME;
  try {
    return execFileSync("/usr/libexec/java_home", ["-v", "21"], { encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim();
  } catch {
    return undefined;
  }
}

function buildServerIfNeeded() {
  if (!existsSync(join(SERVER_ROOT, "pom.xml")) || !existsSync(WEB_SRC)) fail("the TogetherTunes server isn't in " + SERVER_ROOT);
  const stale = existsSync(WEB_JS) ? staleModules() : ["(no compiled web modules)"];
  if (stale.length === 0) return;
  log("compiled web modules missing or out of date (" + stale.slice(0, 5).join(", ") + (stale.length > 5 ? ", …" : "")
    + "): mvn -q package -DskipTests in " + SERVER_ROOT);
  const env = { ...process.env };
  const jh = javaHome();
  if (jh) env.JAVA_HOME = jh;
  try {
    execFileSync("mvn", ["-q", "package", "-DskipTests"], { cwd: SERVER_ROOT, env, stdio: ["ignore", "inherit", "inherit"] });
  } catch {
    fail("mvn package -DskipTests failed in " + SERVER_ROOT);
  }
  const still = staleModules();
  if (still.length > 0) fail("still out of date after the build: " + still.join(", "));
}

function git(...args) {
  return execFileSync("git", ["-C", SERVER_ROOT, ...args], { encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim();
}

async function main() {
  const wanted = process.argv.slice(2);
  for (const m of wanted) if (!MODULES.includes(m)) fail("unknown module " + m + " (known: " + MODULES.join(", ") + ")");
  buildServerIfNeeded();
  const serverCommit = git("rev-parse", "--short=7", "HEAD");
  const serverDirty = git("status", "--porcelain", "--", "web/src") !== "";
  if (serverDirty) log("note: ../web/src has uncommitted changes; the traces say so (serverDirty)");

  installGlobals();
  const web = (name) => import(pathToFileURL(join(WEB_JS, name + ".js")).href);
  mkdirSync(OUT_DIR, { recursive: true });
  const modules = wanted.length > 0 ? wanted : MODULES;
  for (const name of modules) {
    const { record } = await import(pathToFileURL(join(HERE, "modules", name + ".mjs")).href);
    const trace = await record(web);
    const steps = trace.scenarios.reduce((n, s) => n + s.steps.length, 0);
    const file = { module: trace.module, source: trace.source, serverCommit, serverDirty,
      recordedWith: "tools/webtraces/modules/" + name + ".mjs", description: trace.description, scenarios: trace.scenarios };
    writeFileSync(join(OUT_DIR, name + ".json"), formatTrace(file));
    log(name + ": " + trace.scenarios.length + " scenarios, " + steps + " steps");
  }
  // The index lists every trace file present (also those recorded earlier on their own).
  const traces = readdirSync(OUT_DIR).filter((f) => f.endsWith(".json") && f !== "index.json").map((f) => f.replace(/\.json$/, ""))
    .sort();
  const index = { serverCommit, serverDirty, traces };
  writeFileSync(join(OUT_DIR, "index.json"), JSON.stringify(index, null, 2) + "\n");
  log("wrote " + OUT_DIR + " (server commit " + serverCommit + (serverDirty ? ", web/src dirty" : "") + ")");
}

main().catch((e) => {
  log(e?.stack ?? String(e));
  process.exit(1);
});
