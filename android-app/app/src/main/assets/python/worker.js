"use strict";
importScripts("/python/pyodide.js");
(async () => {
  try {
    const py = await loadPyodide({indexURL: "/python/"});
    self.onmessage = ({data}) => {
      try {
        py.globals.set("_student_code", data.code);
        py.globals.set("_student_stdin", data.stdin);
        py.globals.set("_output_limit", data.outputLimit);
        const result = py.runPython(`
import io, json, sys, traceback

class _OutputLimit(Exception):
    pass

class _LimitedOutput(io.StringIO):
    def write(self, text):
        remaining = _output_limit - self.tell()
        if len(text) > remaining:
            super().write(text[:max(0, remaining)])
            raise _OutputLimit()
        return super().write(text)

_out, _err = _LimitedOutput(), _LimitedOutput()
sys.stdout, sys.stderr, sys.stdin = _out, _err, io.StringIO(_student_stdin)
_status, _exit = "finished", 0
try:
    exec(compile(_student_code, "<学生代码>", "exec"), {"__name__": "__main__"})
except _OutputLimit:
    _status, _exit = "output_limit", None
except SystemExit as error:
    if error.code is None:
        _exit = 0
    elif isinstance(error.code, int):
        _exit = error.code
    else:
        _exit = 1
        try: print(error.code, file=_err)
        except _OutputLimit: _status, _exit = "output_limit", None
except BaseException:
    _exit = 1
    try: traceback.print_exc(file=_err)
    except _OutputLimit: _status, _exit = "output_limit", None
json.dumps({"status": _status, "stdout": _out.getvalue(), "stderr": _err.getvalue(), "exitCode": _exit})
`);
        self.postMessage(JSON.parse(result));
      } catch (_) {
        self.postMessage({status: "error", stdout: "", stderr: "本地 Python 执行失败。", exitCode: null});
      }
    };
    self.postMessage("ready");
  } catch (_) {
    self.postMessage({status: "error", stdout: "", stderr: "无法初始化本地 Python，请检查系统 WebView。", exitCode: null});
  }
})();
