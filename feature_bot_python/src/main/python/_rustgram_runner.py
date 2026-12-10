import asyncio
import ctypes
import io
import json
import logging
import os
import re
import runpy
import ssl
import sys
import threading
import time
import traceback
import urllib.error
import urllib.request
import zipfile

_ROUTER_LOCK = threading.RLock()
_THREAD_SINKS = {}
_THREAD_CONTROLS = {}
_THREAD_TOKENS = {}
_BOT_THREADS = {}
_ORIG_TIME_SLEEP = time.sleep
_ORIG_ASYNCIO_SLEEP = asyncio.sleep
_HOOKS_INSTALLED = False

_MODULE_TO_PYPI = {
    "telegram": "python-telegram-bot",
    "telebot": "pyTelegramBotAPI",
    "bs4": "beautifulsoup4",
    "yaml": "pyyaml",
    "dotenv": "python-dotenv",
    "PIL": "pillow",
    "Crypto": "pycryptodome",
    "dateutil": "python-dateutil",
    "jwt": "PyJWT",
    "aiofiles": "aiofiles",
    "aiosqlite": "aiosqlite",
    "cachetools": "cachetools",
    "jinja2": "Jinja2",
    "colorama": "colorama",
    "httpx": "httpx",
    "requests": "requests",
}


def _redact(text, token=""):
    if not text:
        return ""
    out = text
    if token and len(token) > 10:
        out = out.replace(token, "<BOT_TOKEN>")
    return re.sub(r"\b\d{6,15}:[A-Za-z0-9_-]{24,80}\b", "<BOT_TOKEN>", out)


class _ThreadLogStream(io.TextIOBase):
    def __init__(self, is_err, fallback):
        self._is_err = is_err
        self._fallback = fallback
        self._local = threading.local()

    def writable(self):
        return True

    def write(self, s):
        if not s:
            return 0
        tid = threading.get_ident()
        sink = _THREAD_SINKS.get(tid)
        if sink is None:
            if self._fallback is not None:
                try:
                    return self._fallback.write(s)
                except Exception:
                    pass
            return len(s)
        tok = _THREAD_TOKENS.get(tid, "")
        buf = getattr(self._local, "buf", "") + s
        while "\n" in buf:
            line, buf = buf.split("\n", 1)
            clean = _redact(line.rstrip("\r"), tok)
            try:
                if self._is_err:
                    sink.onStderr(clean)
                else:
                    sink.onStdout(clean)
            except Exception:
                pass
        self._local.buf = buf
        return len(s)

    def flush(self):
        tid = threading.get_ident()
        sink = _THREAD_SINKS.get(tid)
        buf = getattr(self._local, "buf", "")
        if sink is not None and buf:
            tok = _THREAD_TOKENS.get(tid, "")
            clean = _redact(buf.rstrip("\r\n"), tok)
            self._local.buf = ""
            if clean:
                try:
                    if self._is_err:
                        sink.onStderr(clean)
                    else:
                        sink.onStdout(clean)
                except Exception:
                    pass


class _ThreadLoggingHandler(logging.Handler):
    def emit(self, record):
        tid = threading.get_ident()
        sink = _THREAD_SINKS.get(tid)
        if sink is None:
            return
        try:
            msg = _redact(self.format(record), _THREAD_TOKENS.get(tid, ""))
            if record.levelno >= logging.ERROR:
                sink.onStderr(msg)
            else:
                sink.onStdout(msg)
        except Exception:
            pass


def _install_hooks_once():
    global _HOOKS_INSTALLED
    with _ROUTER_LOCK:
        if _HOOKS_INSTALLED:
            return
        _HOOKS_INSTALLED = True
        try:
            import certifi
            os.environ.setdefault("SSL_CERT_FILE", certifi.where())
            os.environ.setdefault("REQUESTS_CA_BUNDLE", certifi.where())
        except Exception:
            pass
        sys.stdout = _ThreadLogStream(False, sys.stdout)
        sys.stderr = _ThreadLogStream(True, sys.stderr)
        root_logger = logging.getLogger()
        handler = _ThreadLoggingHandler()
        handler.setFormatter(logging.Formatter("[%(levelname)s] %(name)s: %(message)s"))
        root_logger.addHandler(handler)

        def cooperative_sleep(seconds):
            tid = threading.get_ident()
            ctl = _THREAD_CONTROLS.get(tid)
            if ctl is None:
                _ORIG_TIME_SLEEP(seconds)
                return
            remaining = max(0.0, float(seconds))
            while remaining > 0.0:
                if ctl.isStopRequested():
                    raise SystemExit(0)
                if ctl.isPaused():
                    ctl.waitIfPaused()
                    continue
                step = min(0.25, remaining)
                _ORIG_TIME_SLEEP(step)
                remaining -= step

        async def cooperative_async_sleep(delay, result=None):
            tid = threading.get_ident()
            ctl = _THREAD_CONTROLS.get(tid)
            if ctl is None:
                return await _ORIG_ASYNCIO_SLEEP(delay, result=result)
            remaining = max(0.0, float(delay))
            while remaining > 0.0:
                if ctl.isStopRequested():
                    raise asyncio.CancelledError("Bot stop requested")
                while ctl.isPaused():
                    if ctl.isStopRequested():
                        raise asyncio.CancelledError("Bot stop requested")
                    await _ORIG_ASYNCIO_SLEEP(0.25)
                step = min(0.25, remaining)
                await _ORIG_ASYNCIO_SLEEP(step)
                remaining -= step
            return result

        time.sleep = cooperative_sleep
        asyncio.sleep = cooperative_async_sleep

        orig_thread_init = threading.Thread.__init__
        orig_thread_run = threading.Thread.run

        def patched_thread_init(self, *args, **kwargs):
            orig_thread_init(self, *args, **kwargs)
            ptid = threading.get_ident()
            with _ROUTER_LOCK:
                if ptid in _THREAD_SINKS:
                    self._rg_parent_ctx = (
                        _THREAD_SINKS[ptid],
                        _THREAD_CONTROLS.get(ptid),
                        _THREAD_TOKENS.get(ptid, ""),
                    )

        def patched_thread_run(self, *args, **kwargs):
            ctx = getattr(self, "_rg_parent_ctx", None)
            ctid = threading.get_ident()
            if ctx is not None:
                sink, ctl, tok = ctx
                with _ROUTER_LOCK:
                    _THREAD_SINKS[ctid] = sink
                    if ctl is not None:
                        _THREAD_CONTROLS[ctid] = ctl
                    _THREAD_TOKENS[ctid] = tok
            try:
                return orig_thread_run(self, *args, **kwargs)
            finally:
                if ctx is not None:
                    with _ROUTER_LOCK:
                        _THREAD_SINKS.pop(ctid, None)
                        _THREAD_CONTROLS.pop(ctid, None)
                        _THREAD_TOKENS.pop(ctid, None)

        threading.Thread.__init__ = patched_thread_init
        threading.Thread.run = patched_thread_run


def _detect_auto_fix(exc, src_dir, entry_file):
    if isinstance(exc, SyntaxError):
        msg = str(exc.msg or "")
        fn = os.path.basename(exc.filename) if exc.filename else entry_file
        ln = int(exc.lineno or 0)
        full_p = exc.filename if (exc.filename and os.path.isfile(exc.filename)) else os.path.join(src_dir, fn)
        if ln > 0 and os.path.isfile(full_p):
            try:
                with open(full_p, "r", encoding="utf-8") as f:
                    lines = f.read().splitlines()
                if 1 <= ln <= len(lines):
                    bad = lines[ln - 1]
                    if "expected ':'" in msg and not bad.rstrip().endswith(":"):
                        fixed = bad.rstrip() + ":"
                        return (
                            f"Добавить ':' в строке {ln}",
                            f"В файле {fn}:{ln} пропущено двоеточие в конце конструкции.",
                            fn,
                            ln,
                            fixed,
                        )
                    if "TabError" in type(exc).__name__ or "inconsistent use of tabs" in msg:
                        fixed = bad.replace("\t", "    ")
                        return (
                            f"Заменить табуляцию на 4 пробела ({ln})",
                            f"Смешаны табы и пробелы в {fn}:{ln}.",
                            fn,
                            ln,
                            fixed,
                        )
            except Exception:
                pass
    return ("", "", "", 0, "")


def run_bot_entry(bot_id, src_dir, venv_dir, data_dir, entry_file, bot_token, env_pairs, log_sink, control):
    _install_hooks_once()
    tid = threading.get_ident()
    with _ROUTER_LOCK:
        _THREAD_SINKS[tid] = log_sink
        _THREAD_CONTROLS[tid] = control
        _THREAD_TOKENS[tid] = bot_token or ""
        _BOT_THREADS[bot_id] = tid

    os.makedirs(src_dir, exist_ok=True)
    site_dir = os.path.join(venv_dir, "site-packages")
    os.makedirs(site_dir, exist_ok=True)
    os.makedirs(data_dir, exist_ok=True)

    added_paths = [src_dir, site_dir]
    for p in reversed(added_paths):
        if p not in sys.path:
            sys.path.insert(0, p)

    prev_env = {}
    updates = {"BOT_TOKEN": bot_token or "", "BOT_ID": bot_id, "BOT_DATA_DIR": data_dir}
    if env_pairs:
        for k, v in env_pairs.items():
            updates[str(k)] = str(v)
    for k, v in updates.items():
        prev_env[k] = os.environ.get(k)
        os.environ[k] = v

    prev_cwd = os.getcwd()
    exit_code = 0
    missing_pkg = ""
    error_summary = ""
    fix_tuple = ("", "", "", 0, "")

    try:
        os.chdir(data_dir)
        entry_path = os.path.join(src_dir, entry_file)
        if not os.path.isfile(entry_path):
            raise FileNotFoundError(f"Entry file not found: {entry_file}")

        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        try:
            init_globals = {
                "__name__": "__main__",
                "__file__": entry_path,
                "__bot_id__": bot_id,
                "__bot_token__": bot_token or "",
            }
            runpy.run_path(entry_path, init_globals=init_globals, run_name="__main__")
        finally:
            try:
                pending = asyncio.all_tasks(loop)
                for task in pending:
                    task.cancel()
                if pending:
                    loop.run_until_complete(asyncio.gather(*pending, return_exceptions=True))
                loop.close()
            except Exception:
                pass
    except SystemExit as se:
        exit_code = int(se.code) if isinstance(se.code, int) else 0
    except KeyboardInterrupt:
        exit_code = 0
    except BaseException as exc:
        if control.isStopRequested():
            exit_code = 0
        else:
            exit_code = 1
            tb_text = _redact(traceback.format_exc(), bot_token or "")
            error_summary = f"{type(exc).__name__}: {_redact(str(exc), bot_token or '')}"
            for line in tb_text.splitlines():
                log_sink.onStderr(line)
            if isinstance(exc, ModuleNotFoundError) or isinstance(exc, ImportError):
                mod_name = getattr(exc, "name", "") or ""
                if not mod_name:
                    m = re.search(r"No module named ['\"]([^'\"]+)['\"]", str(exc))
                    if m:
                        mod_name = m.group(1)
                root_mod = mod_name.split(".")[0].strip()
                if root_mod:
                    missing_pkg = _MODULE_TO_PYPI.get(root_mod, root_mod)
            fix_tuple = _detect_auto_fix(exc, src_dir, entry_file)
    finally:
        try:
            sys.stdout.flush()
            sys.stderr.flush()
        except Exception:
            pass
        try:
            os.chdir(prev_cwd)
        except Exception:
            pass
        with _ROUTER_LOCK:
            _THREAD_SINKS.pop(tid, None)
            _THREAD_CONTROLS.pop(tid, None)
            _THREAD_TOKENS.pop(tid, None)
            if _BOT_THREADS.get(bot_id) == tid:
                _BOT_THREADS.pop(bot_id, None)
            other_active = bool(_BOT_THREADS)
        if not other_active:
            for k, old_v in prev_env.items():
                if old_v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = old_v

    return [
        exit_code,
        missing_pkg,
        error_summary,
        fix_tuple[0],
        fix_tuple[1],
        fix_tuple[2],
        fix_tuple[3],
        fix_tuple[4],
    ]


def request_stop(bot_id):
    with _ROUTER_LOCK:
        tid = _BOT_THREADS.get(bot_id)
    if tid is None:
        return False
    try:
        res = ctypes.pythonapi.PyThreadState_SetAsyncExc(
            ctypes.c_ulong(tid), ctypes.py_object(SystemExit)
        )
        if res > 1:
            ctypes.pythonapi.PyThreadState_SetAsyncExc(ctypes.c_ulong(tid), None)
        return res >= 1
    except Exception:
        return False


def _marker_allows(req_str):
    if ";" not in req_str:
        return True
    _, marker = req_str.split(";", 1)
    m = marker.strip()
    if "extra ==" in m or "extra==" in m:
        return False
    if "sys_platform" in m and ("win32" in m or "darwin" in m) and "linux" not in m:
        return False
    if "platform_system" in m and ("Windows" in m or "Darwin" in m) and "Linux" not in m:
        return False
    if "python_version" in m:
        pv_match = re.search(r"python_version\s*<\s*['\"](\d+\.\d+)['\"]", m)
        if pv_match:
            try:
                ver = tuple(int(x) for x in pv_match.group(1).split("."))
                if (sys.version_info.major, sys.version_info.minor) >= ver:
                    return False
            except Exception:
                pass
    return True


def _extract_pkg_name(req_str):
    base = req_str.split(";", 1)[0].strip()
    m = re.match(r"^([A-Za-z0-9._-]+)", base)
    return m.group(1) if m else ""


def pip_install_packages(venv_dir, packages, log_sink):
    _install_hooks_once()
    site_dir = os.path.join(venv_dir, "site-packages")
    os.makedirs(site_dir, exist_ok=True)
    ctx = ssl.create_default_context()
    try:
        import certifi
        ctx.load_verify_locations(certifi.where())
    except Exception:
        pass

    installed = []
    visited = set()
    queue = [str(p).strip() for p in packages if str(p).strip()]

    while queue:
        raw_spec = queue.pop(0)
        pkg_name = _extract_pkg_name(raw_spec)
        norm = re.sub(r"[-_.]+", "-", pkg_name).lower()
        if not norm or norm in visited:
            continue
        visited.add(norm)

        log_sink.onStdout(f"pip: поиск {pkg_name} на PyPI...")
        meta_url = f"https://pypi.org/pypi/{pkg_name}/json"
        try:
            req = urllib.request.Request(meta_url, headers={"User-Agent": "RustGram-BotStudio-Pip/1.0"})
            with urllib.request.urlopen(req, timeout=20, context=ctx) as resp:
                data = json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as he:
            msg = f"pip: пакет '{pkg_name}' не найден (HTTP {he.code})"
            log_sink.onStderr(msg)
            return [False, installed, msg]
        except Exception as e:
            msg = f"pip: ошибка сети при поиске '{pkg_name}': {e}"
            log_sink.onStderr(msg)
            return [False, installed, msg]

        info = data.get("info", {})
        version = info.get("version", "")
        urls = data.get("urls", [])
        wheel = None
        for u in urls:
            fn = str(u.get("filename", ""))
            if fn.endswith("-py3-none-any.whl") or fn.endswith("-py2.py3-none-any.whl"):
                wheel = u
                break
        if wheel is None:
            msg = (
                f"pip: пакет '{pkg_name}' требует нативную компиляцию C/Rust расширений без pure-Python wheel для Android"
            )
            log_sink.onStderr(msg)
            return [False, installed, msg]

        whl_url = wheel["url"]
        whl_name = wheel["filename"]
        log_sink.onStdout(f"pip: скачивание {whl_name}...")
        tmp_whl = os.path.join(venv_dir, whl_name)
        try:
            req_w = urllib.request.Request(whl_url, headers={"User-Agent": "RustGram-BotStudio-Pip/1.0"})
            with urllib.request.urlopen(req_w, timeout=45, context=ctx) as resp, open(tmp_whl, "wb") as out_f:
                out_f.write(resp.read())
            with zipfile.ZipFile(tmp_whl, "r") as zf:
                zf.extractall(site_dir)
        except Exception as e:
            msg = f"pip: не удалось установить {whl_name}: {e}"
            log_sink.onStderr(msg)
            return [False, installed, msg]
        finally:
            if os.path.exists(tmp_whl):
                try:
                    os.remove(tmp_whl)
                except Exception:
                    pass

        installed.append(f"{pkg_name}=={version}")
        log_sink.onStdout(f"pip: установлено {pkg_name}=={version}")

        for req_dep in info.get("requires_dist") or []:
            if _marker_allows(req_dep):
                dep_name = _extract_pkg_name(req_dep)
                dep_norm = re.sub(r"[-_.]+", "-", dep_name).lower()
                if dep_norm and dep_norm not in visited:
                    queue.append(dep_name)

    return [True, installed, f"Установлено пакетов: {len(installed)}"]


def pip_list_packages(venv_dir):
    site_dir = os.path.join(venv_dir, "site-packages")
    out = []
    if os.path.isdir(site_dir):
        for entry in sorted(os.listdir(site_dir)):
            if entry.endswith(".dist-info"):
                base = entry[: -len(".dist-info")]
                if "-" in base:
                    name, ver = base.rsplit("-", 1)
                    out.append(f"{name}=={ver}")
                else:
                    out.append(base)
    return out
