"use strict";
window.pythonResult = null;
window.startPython = (code, stdin, timeoutSeconds, outputLimit) => {
  let worker;
  try { worker = new Worker("/python/worker.js"); }
  catch (_) {
    window.pythonResult = {status: "unavailable", stdout: "", stderr: "系统 WebView 不支持本机 Python 运行环境。", exitCode: null};
    return;
  }
  let partialOut = "", partialErr = "";
  let running = false, finished = false;
  let timer = setTimeout(() => {
    if (finished) return;
    finished = true;
    worker.terminate();
    window.pythonResult = {status: "unavailable", stdout: "", stderr: "本机 Python 初始化超时", exitCode: null};
  }, 30000);
  window.stopPython = () => {
    if (finished) return;
    finished = true;
    clearTimeout(timer);
    worker.terminate();
    window.pythonResult = {status: "cancelled", stdout: partialOut, stderr: partialErr, exitCode: null};
  };
  worker.onmessage = (event) => {
    if (finished) return;
    if (event.data === "ready") {
      if (running) return;
      clearTimeout(timer);
      running = true;
      timer = setTimeout(() => {
        if (finished) return;
        finished = true;
        worker.terminate();
        window.pythonResult = {status: "timeout", stdout: partialOut, stderr: partialErr, exitCode: null};
      }, timeoutSeconds * 1000);
      worker.postMessage({code, stdin, outputLimit});
      return;
    }
    if (event.data && event.data.type === "output") {
      if (event.data.stream === "stdout" && typeof event.data.text === "string") partialOut = event.data.text.slice(0, outputLimit * 2);
      if (event.data.stream === "stderr" && typeof event.data.text === "string") partialErr = event.data.text.slice(0, outputLimit * 2);
      return;
    }
    clearTimeout(timer);
    finished = true;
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
      // After dispatch, user code may itself send worker messages. Never treat one as
      // an initialization failure: that could execute the same program twice.
      status: outTruncated || errTruncated ? "output_limit" : (running && data.status === "unavailable" ? "error" : data.status),
      stdout: limitedOut, stderr: limitedErr,
      exitCode: Number.isInteger(data.exitCode) ? data.exitCode : null
    };
  };
  worker.onerror = () => {
    if (finished) return;
    finished = true;
    clearTimeout(timer);
    worker.terminate();
    window.pythonResult = {status: running ? "error" : "unavailable", stdout: "", stderr: running ? "本地 Python 执行中断。" : "本地 Python 运行环境启动失败。", exitCode: null};
  };
};
