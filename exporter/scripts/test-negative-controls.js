// Runs the exporter runner against the negative-control test namespace
// (exporter-tests.negative-control-test) and asserts that a failing async
// test body makes the run exit 1 without skipping the tests after it.
//
// Usage, from the exporter directory, after `pnpm run build:test`:
//   node scripts/test-negative-controls.js

import { spawnSync } from "node:child_process";

const NAMESPACE = "exporter-tests.negative-control-test";
const REJECTING = `${NAMESPACE}/rejecting-async-body-is-reported-as-an-error`;
const AFTER = `${NAMESPACE}/test-after-the-rejecting-body-still-runs`;
const DUPLICATE_DONE = `${NAMESPACE}/duplicate-done-calls-finish-the-test-once`;
const AFTER_DUPLICATE_DONE = `${NAMESPACE}/test-after-duplicate-done-runs-once`;
const AFTER_DONE = `${NAMESPACE}/rejecting-body-after-done-makes-the-run-fail`;

const checks = [];
const check = (ok, label) => {
  checks.push({ ok, label });
  process.stdout.write(`${ok ? "ok" : "FAIL"} - ${label}\n`);
};

const result = spawnSync(
  "node",
  ["target/tests/test.js", "--focus", NAMESPACE],
  {
    stdio: ["ignore", "pipe", "pipe"],
    maxBuffer: 64 * 1024 * 1024,
    env: { ...process.env, PENPOT_SECRET_KEY: process.env.PENPOT_SECRET_KEY ?? "test-secret-key" },
  },
);

const stdout = result.stdout?.toString() ?? "";
const stderr = result.stderr?.toString() ?? "";
const output = `${stdout}\n${stderr}`;

// The focus run must refuse an unknown namespace, so a typo here is a
// failure rather than a silent pass.
check(result.status === 1, `runner exits 1 (got ${result.status})`);
check(
  output.includes(`Uncaught exception, not in assertion.`) &&
    output.includes(`negative control: async body rejected`),
  "a rejecting async body is reported as a test error",
);
check(output.includes(`  ▸ ${REJECTING}`), "the rejecting test ran");
check(output.includes(`  ▸ ${AFTER}`), "the test after the rejecting body ran");
check(output.includes(`  ▸ ${DUPLICATE_DONE}`), "the duplicate-done control ran");
check(
  output.split(`  ▸ ${AFTER_DUPLICATE_DONE}`).length - 1 === 1,
  "the test after duplicate completion ran exactly once",
);
check(
  output.includes(`  ▸ ${AFTER_DONE}`),
  "the test with a post-done rejection ran",
);
check(
  /Ran 5 tests containing 3 assertions\./.test(output),
  "the summary counts all five tests",
);
check(
  /0 failures, 1 errors\./.test(output),
  "the summary counts the rejecting body as one error",
);
check(
  output.includes("Unhandled promise rejection in exporter tests:"),
  "a rejection after done is recorded",
);

const failed = checks.filter((c) => !c.ok);
if (failed.length > 0) {
  process.stderr.write(`\n${failed.length} negative control check(s) failed\n`);
  process.exit(1);
}
process.stdout.write("\nAll negative controls passed.\n");
