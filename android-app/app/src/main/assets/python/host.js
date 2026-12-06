"use strict";
window.pythonResult = null;
window.startPython = (code, stdin) => {
  const worker = new Worker("/python/worker.js");
  let timer;
  worker.onmessage = (event) => {
    if (event.data === "ready") {
      timer = setTimeout(() => {
        worker.terminate();
        window.pythonResult = {status: "timeout", stdout: "", stderr: "运行超过 8 秒，已终止。", exitCode: null};
      }, 8000);
      worker.postMessage({code, stdin});
      return;
    }
    clearTimeout(timer);
    worker.terminate();
    const data = event.data || {};
    const stdout = typeof data.stdout === "string" ? data.stdout : "";
    const stderr = typeof data.stderr === "string" ? data.stderr : "";
    window.pythonResult = {
      status: stdout.length > 8192 || stderr.length > 8192 ? "output_limit" : data.status,
      stdout: stdout.slice(0, 8192), stderr: stderr.slice(0, 8192),
      exitCode: Number.isInteger(data.exitCode) ? data.exitCode : null
    };
  };
  worker.onerror = () => {
    clearTimeout(timer);
    worker.terminate();
    window.pythonResult = {status: "error", stdout: "", stderr: "本地 Python 运行环境启动失败。", exitCode: null};
  };
};
