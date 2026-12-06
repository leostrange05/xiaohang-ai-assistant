"use strict";
window.pythonResult = null;
window.startPython = (code, stdin, timeoutSeconds, outputLimit) => {
  const worker = new Worker("/python/worker.js");
  let timer;
  worker.onmessage = (event) => {
    if (event.data === "ready") {
      timer = setTimeout(() => {
        worker.terminate();
        window.pythonResult = {status: "timeout", stdout: "", stderr: `运行超过 ${timeoutSeconds} 秒，已终止。`, exitCode: null};
      }, timeoutSeconds * 1000);
      worker.postMessage({code, stdin, outputLimit});
      return;
    }
    clearTimeout(timer);
    worker.terminate();
    const data = event.data || {};
    const stdout = typeof data.stdout === "string" ? data.stdout : "";
    const stderr = typeof data.stderr === "string" ? data.stderr : "";
    const clip = (value) => {
      let text = "", count = 0;
      for (const character of value) {
        if (count++ === outputLimit) return [text, true];
        text += character;
      }
      return [text, false];
    };
    const [limitedOut, outTruncated] = clip(stdout);
    const [limitedErr, errTruncated] = clip(stderr);
    window.pythonResult = {
      status: outTruncated || errTruncated ? "output_limit" : data.status,
      stdout: limitedOut, stderr: limitedErr,
      exitCode: Number.isInteger(data.exitCode) ? data.exitCode : null
    };
  };
  worker.onerror = () => {
    clearTimeout(timer);
    worker.terminate();
    window.pythonResult = {status: "error", stdout: "", stderr: "本地 Python 运行环境启动失败。", exitCode: null};
  };
};
