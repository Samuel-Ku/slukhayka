import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";

function fixture(t) {
  const cwd = mkdtempSync(join(tmpdir(), "Слухайка mock "));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  for (const name of ["inventory.mjs", "purge.mjs"]) {
    copyFileSync(new URL(name, import.meta.url), join(cwd, name));
  }
  writeFileSync(join(cwd, "mock.json"), JSON.stringify({
    project_info: { project_id: "fixture" }, client: [{ api_key: [{ current_key: "fake" }] }],
  }));
  writeFileSync(join(cwd, "offline.cjs"), "global.fetch = async () => ({ok:true,json:async()=>({})});");
  const admin = join(cwd, "node_modules/firebase-admin");
  mkdirSync(admin, { recursive: true });
  writeFileSync(join(admin, "package.json"), JSON.stringify({
    type: "module", exports: { "./app": "./mock.js", "./firestore": "./mock.js" },
  }));
  writeFileSync(join(admin, "mock.js"), `
    export const cert = x => x, initializeApp = x => x;
    const rows = {
      book_durations: [{durationSeconds: 700}, {durationSeconds: 52}],
      book_duration_conflicts: [{candidateSeconds: 12}],
      book_profiles: [{totalDurationSeconds: 42}],
    };
    export function getFirestore() {
      const writes = [];
      const record = (ref, condition) => writes.push([ref, condition?.lastUpdateTime]);
      return {
        collection: name => ({
          get: async () => ({docs: rows[name].map((data, id) => ({
            id: String(id), data: () => data, updateTime: name + "/" + id,
          }))}),
          doc: id => name + "/" + id,
        }),
        doc: path => path,
        batch: () => ({
          update: (ref, fields, condition) => record(ref, condition),
          delete: record,
          commit: async () => {
            if (writes.length !== 4 || writes.some(([ref, time]) => time !== ref))
              throw Error("missing snapshot precondition");
            if (process.env.STALE) throw Error("stale snapshot");
            console.log("mock committed");
          },
        }),
      };
    }
  `);
  return {
    backup: join(cwd, "backup.json"),
    run: (args, stale = "") => spawnSync(process.execPath, ["--require", "./offline.cjs", ...args], {
      cwd, encoding: "utf8", env: { GOOGLE_SERVICES_JSON: "mock.json",
        GOOGLE_APPLICATION_CREDENTIALS: "mock.json", STALE: stale },
    }),
  };
}

test("inventory runs directly from a Unicode path with spaces", t => {
  const result = fixture(t).run(["inventory.mjs"]);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /fixture/);
});

test("dry run reads QuerySnapshot.docs and apply preserves prior backups", t => {
  const { run, backup } = fixture(t);
  const args = ["purge.mjs", "--backup", backup];
  const dry = run(args);
  assert.equal(dry.status, 0, dry.stderr);
  assert.match(dry.stdout, /сухий прогін/);
  assert.doesNotMatch(dry.stdout, /mock committed/);
  args.push("--apply");
  const applied = run(args);
  assert.equal(applied.status, 0, applied.stderr);
  assert.match(applied.stdout, /mock committed/);
  assert.equal(JSON.parse(readFileSync(backup)).remove.length, 2);
  writeFileSync(backup, "original");
  const retry = run(args);
  assert.match(retry.stderr, /EEXIST/);
  assert.doesNotMatch(retry.stdout, /mock committed/);
  assert.equal(readFileSync(backup, "utf8"), "original");
});

test("a stale write fails after the backup and is never reported as applied", t => {
  const { run, backup } = fixture(t);
  const result = run(["purge.mjs", "--backup", backup, "--apply"], "yes");
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /stale snapshot/);
  assert.doesNotMatch(result.stdout, /застосовано/);
  assert.equal(JSON.parse(readFileSync(backup)).stamp.length, 1);
});
