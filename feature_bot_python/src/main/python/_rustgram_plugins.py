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


class AppEvent:
    START = "START"
    STOP = "STOP"
    PAUSE = "PAUSE"
    RESUME = "RESUME"


class MenuItemType:
    MESSAGE_CONTEXT_MENU = "MESSAGE_CONTEXT_MENU"
    DRAWER_MENU = "DRAWER_MENU"
    CHAT_ACTION_MENU = "CHAT_ACTION_MENU"
    PROFILE_ACTION_MENU = "PROFILE_ACTION_MENU"


class MenuItemData:
    def __init__(self, menu_type="", text="", on_click=None, icon="", subtext="", priority=0, condition=None):
        self.menu_type = menu_type
        self.text = text
        self.on_click = on_click
        self.icon = icon
        self.subtext = subtext
        self.priority = priority
        self.condition = condition


def _jclass_safe(name):
    try:
        from java import jclass
        return jclass(name)
    except Exception:
        return None


class _BasePlugin:
    def __init__(self):
        self._settings_store = {}
        self._hooks = []
        self._menu_items = []

    def get_setting(self, key, default=None):
        return self._settings_store.get(key, default)

    def set_setting(self, key, value, reload_settings=False):
        self._settings_store[key] = value

    def on_plugin_load(self):
        pass

    def on_plugin_unload(self):
        pass

    def on_app_event(self, event_type):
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

    def add_menu_item(self, item):
        self._menu_items.append(item)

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
        "AppEvent": AppEvent,
        "MenuItemData": MenuItemData,
        "MenuItemType": MenuItemType,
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

    def _get_account():
        uc = _jclass_safe("org.telegram.messenger.UserConfig")
        if uc is not None:
            try:
                return int(uc.selectedAccount)
            except Exception:
                pass
        return 0

    def _get_account_instance(account=None):
        cls = _jclass_safe("org.telegram.messenger.AccountInstance")
        if cls is None:
            return None
        try:
            return cls.getInstance(_get_account() if account is None else int(account))
        except Exception:
            return None

    def _get_connections_manager(account=None):
        ai = _get_account_instance(account)
        if ai is not None:
            try:
                return ai.getConnectionsManager()
            except Exception:
                pass
        cls = _jclass_safe("org.telegram.tgnet.ConnectionsManager")
        return cls.getInstance(_get_account() if account is None else int(account)) if cls else None

    def _get_messages_controller(account=None):
        ai = _get_account_instance(account)
        if ai is not None:
            try:
                return ai.getMessagesController()
            except Exception:
                pass
        return None

    def _get_user_config(account=None):
        ai = _get_account_instance(account)
        if ai is not None:
            try:
                return ai.getUserConfig()
            except Exception:
                pass
        return None

    def _get_notification_center(account=None):
        cls = _jclass_safe("org.telegram.messenger.NotificationCenter")
        return cls.getInstance(_get_account() if account is None else int(account)) if cls else None

    def _find_class(name):
        cls = _jclass_safe("java.lang.Class")
        if cls is None:
            return None
        try:
            return cls.forName(name)
        except Exception:
            return None

    def _get_private_field(obj, field_name):
        if obj is None:
            return None
        try:
            cls = obj.getClass()
            while cls is not None:
                try:
                    f = cls.getDeclaredField(field_name)
                    f.setAccessible(True)
                    return f.get(obj)
                except Exception:
                    cls = cls.getSuperclass()
        except Exception:
            pass
        return None

    def _set_private_field(obj, field_name, value):
        if obj is None:
            return False
        try:
            cls = obj.getClass()
            while cls is not None:
                try:
                    f = cls.getDeclaredField(field_name)
                    f.setAccessible(True)
                    f.set(obj, value)
                    return True
                except Exception:
                    cls = cls.getSuperclass()
        except Exception:
            pass
        return False

    client_utils_mod = _make_module("client_utils", {
        "run_on_queue": android_utils_mod.run_on_queue,
        "get_account_instance": _get_account_instance,
        "get_connections_manager": _get_connections_manager,
        "get_messages_controller": _get_messages_controller,
        "get_user_config": _get_user_config,
        "get_notification_center": _get_notification_center,
        "get_last_fragment": lambda: None,
        "send_message": lambda *a, **kw: None,
    })

    hook_utils_mod = _make_module("hook_utils", {
        "find_class": _find_class,
        "get_private_field": _get_private_field,
        "set_private_field": _set_private_field,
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
