// Run with `node android-app/tests/python-host.test.cjs` from the repository root.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

let worker;
const timers = [];
class FakeWorker {
  constructor() { worker = this; this.sent = []; }
  postMessage(message) { this.sent.push(message); }
  terminate() { this.terminated = true; }
}
const context = {
  window: {}, Worker: FakeWorker,
  setTimeout: (callback) => { timers.push(callback); return timers.length; },
  clearTimeout: () => {},
};
const host = path.join(__dirname, "../app/src/main/assets/python/host.js");
vm.runInNewContext(fs.readFileSync(host, "utf8"), context);
const start = () => context.window.startPython("student code", "input", 8, 256);

start();
worker.onerror();
assert.equal(context.window.pythonResult.status, "unavailable");
assert.equal(worker.sent.length, 0);

start();
worker.onmessage({data: "ready"});
worker.onmessage({data: "ready"});
assert.equal(worker.sent.length, 1);
worker.onmessage({data: {status: "unavailable", stderr: "unexpected"}});
assert.equal(context.window.pythonResult.status, "error");

start();
context.window.stopPython();
worker.onmessage({data: "ready"});
assert.equal(context.window.pythonResult.status, "cancelled");
assert.equal(worker.sent.length, 0);

start();
timers.at(-1)();
worker.onmessage({data: "ready"});
assert.equal(context.window.pythonResult.status, "unavailable");
assert.equal(worker.sent.length, 0);

console.log("Python host routing checks passed");
