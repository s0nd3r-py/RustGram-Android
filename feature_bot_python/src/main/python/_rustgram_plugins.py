"""Neutral CPython 3.11 compatibility runtime for .plugin scripts in RustGram."""

import json
import sys
import threading
import types

_LOCK = threading.RLock()
_PLUGINS = {}  # plugin_id -> {"hash": int, "instance": BasePlugin, "settings": dict}
_SHIMS_INSTALLED = False


class HookStrategy:
    DEFAULT = 0
    CANCEL = 1
    MODIFY = 2
    MODIFY_FINAL = 3


class HookResult:
    def __init__(self, strategy=HookStrategy.DEFAULT, params=None, response=None, error=None):
        self.strategy = strategy
        self.params = params
        self.response = response
        self.error = error


class _SendParams:
    def __init__(self, message, peer=0):
        self.message = message
        self.peer = peer
        self.replyToMsg = None
        self.replyToTopMsg = None
        self.entities = None


class _BaseSetting:
    def __init__(self, kind, key="", text="", subtext="", default=None, items=None, on_change=None):
        self.kind = kind
        self.key = key
        self.text = text
        self.subtext = subtext
        self.default = default
        self.items = list(items) if items else []
        self.on_change = on_change


class _MethodHook:
    def before_hooked_method(self, param):
        pass

    def after_hooked_method(self, param):
        pass


class _MethodReplacement(_MethodHook):
    def replace_hooked_method(self, param):
        pass


class _BasePlugin:
    def __init__(self):
        self._settings_store = {}
        self._hooks = []

    def get_setting(self, key, default=None):
        return self._settings_store.get(key, default)

    def set_setting(self, key, value, reload_settings=False):
        self._settings_store[key] = value

    def on_plugin_load(self):
        pass

    def on_plugin_unload(self):
        pass

    def create_settings(self):
        return []

    def on_send_message_hook(self, account, params):
        return HookResult()

    def on_request_hook(self, account, method_name, request):
        return HookResult()

    def add_on_send_message_hook(self, priority=0):
        pass

    def add_hook(self, name, match_substring=False, priority=0):
        self._hooks.append((name, match_substring, priority))

    def hook_method(self, *args, **kwargs):
        return None

    def unhook_method(self, *args, **kwargs):
        pass

    def log(self, message):
        print(f"[plugin] {message}")


def _make_module(name, attrs):
    mod = types.ModuleType(name)
    for k, v in attrs.items():
        setattr(mod, k, v)
    return mod


def _install_shims():
    global _SHIMS_INSTALLED
    if _SHIMS_INSTALLED:
        return
    _SHIMS_INSTALLED = True

    base_plugin_mod = _make_module("base_plugin", {
        "BasePlugin": _BasePlugin,
        "HookResult": HookResult,
        "HookStrategy": HookStrategy,
        "Strategy": HookStrategy,
        "MethodHook": _MethodHook,
        "MethodReplacement": _MethodReplacement,
        "XposedHook": _MethodHook,
    })

    ui_pkg = _make_module("ui", {})
    ui_settings_mod = _make_module("ui.settings", {
        "Header": lambda text="": _BaseSetting("header", text=text),
        "Divider": lambda text="": _BaseSetting("divider", text=text),
        "Switch": lambda key="", text="", default=False, subtext="", on_change=None, **kw: _BaseSetting("switch", key=key, text=text, default=default, subtext=subtext, on_change=on_change),
        "Input": lambda key="", text="", default="", subtext="", on_change=None, **kw: _BaseSetting("input", key=key, text=text, default=default, subtext=subtext, on_change=on_change),
        "EditText": lambda key="", hint="", default="", multiline=False, on_change=None, **kw: _BaseSetting("input", key=key, text=hint, default=default, on_change=on_change),
        "Selector": lambda key="", text="", default=0, items=None, on_change=None, **kw: _BaseSetting("selector", key=key, text=text, default=default, items=items, on_change=on_change),
        "Text": lambda text="", subtext="", **kw: _BaseSetting("text", text=text, subtext=subtext),
    })
    ui_bulletin_mod = _make_module("ui.bulletin", {
        "BulletinHelper": type("BulletinHelper", (), {
            "show_info": staticmethod(lambda msg, *a, **kw: print(f"[bulletin:info] {msg}")),
            "show_success": staticmethod(lambda msg, *a, **kw: print(f"[bulletin:ok] {msg}")),
            "show_error": staticmethod(lambda msg, *a, **kw: print(f"[bulletin:err] {msg}")),
        })
    })
    ui_pkg.settings = ui_settings_mod
    ui_pkg.bulletin = ui_bulletin_mod

    android_utils_mod = _make_module("android_utils", {
        "log": lambda msg: print(f"[plugin] {msg}"),
        "run_on_ui_thread": lambda fn, *a, **kw: fn(*a, **kw),
        "run_on_queue": lambda fn, *a, **kw: threading.Thread(target=fn, args=a, kwargs=kw, daemon=True).start(),
    })

    client_utils_mod = _make_module("client_utils", {
        "run_on_queue": android_utils_mod.run_on_queue,
        "get_last_fragment": lambda: None,
        "get_messages_controller": lambda: None,
        "get_user_config": lambda: None,
        "send_message": lambda *a, **kw: None,
    })

    hook_utils_mod = _make_module("hook_utils", {
        "find_class": lambda *a, **kw: None,
        "get_private_field": lambda *a, **kw: None,
        "set_private_field": lambda *a, **kw: None,
    })

    for mod_name, mod in (
        ("base_plugin", base_plugin_mod),
        ("ui", ui_pkg),
        ("ui.settings", ui_settings_mod),
        ("ui.bulletin", ui_bulletin_mod),
        ("android_utils", android_utils_mod),
        ("client_utils", client_utils_mod),
        ("hook_utils", hook_utils_mod),
    ):
        sys.modules.setdefault(mod_name, mod)


def _load_or_get(plugin_id, source_code, settings_dict):
    _install_shims()
    code_hash = hash(source_code)
    entry = _PLUGINS.get(plugin_id)
    if entry is not None and entry["hash"] == code_hash:
        inst = entry["instance"]
        inst._settings_store = dict(settings_dict)
        return inst

    ns = {"__name__": f"rustgram_plugin_{plugin_id}"}
    exec(compile(source_code, f"{plugin_id}.plugin", "exec"), ns)

    plugin_cls = None
    for val in ns.values():
        if isinstance(val, type) and issubclass(val, _BasePlugin) and val is not _BasePlugin:
            plugin_cls = val
            break
    if plugin_cls is None:
        return None

    inst = plugin_cls()
    inst._settings_store = dict(settings_dict)
    try:
        inst.on_plugin_load()
    except Exception:
        pass
    _PLUGINS[plugin_id] = {"hash": code_hash, "instance": inst}
    return inst


def run_send_hook(plugin_id, source_code, settings_json, message):
    """Execute on_send_message_hook for a single plugin in CPython 3.11.

    Returns [status, result_text, error_message] where status is:
    "default" | "modified" | "cancelled" | "error"
    """
    with _LOCK:
        try:
            settings = json.loads(settings_json) if settings_json else {}
            if not isinstance(settings, dict):
                settings = {}
            inst = _load_or_get(plugin_id, source_code, settings)
            if inst is None:
                return ["default", message, ""]
            params = _SendParams(message)
            result = inst.on_send_message_hook(0, params)
            if result is None:
                if params.message != message:
                    return ["modified", str(params.message), ""]
                return ["default", message, ""]
            strategy = getattr(result, "strategy", HookStrategy.DEFAULT)
            if strategy == HookStrategy.CANCEL:
                return ["cancelled", message, ""]
            if strategy in (HookStrategy.MODIFY, HookStrategy.MODIFY_FINAL):
                out_params = getattr(result, "params", None) or params
                out_msg = str(getattr(out_params, "message", params.message))
                if out_msg != message:
                    return ["modified", out_msg, ""]
            return ["default", message, ""]
        except Exception as exc:
            return ["error", message, f"{type(exc).__name__}: {exc}"]
