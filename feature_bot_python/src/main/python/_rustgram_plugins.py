"""Neutral CPython 3.11 compatibility runtime for .plugin scripts in RustGram."""

import copy
import json
import os
import sys
import tempfile
import threading
import traceback
import types

_LOCK = threading.RLock()
_PLUGINS = {}  # plugin_id -> {"hash": int, "instance": BasePlugin, "schema_items": list}
_SHIMS_INSTALLED = False
_SETTINGS_PATH = None
_SETTINGS_CACHE = {}


class HookStrategy:
    DEFAULT = 0
    CANCEL = 1
    MODIFY = 2
    MODIFY_FINAL = 3


class HookResult:
    def __init__(self, strategy=HookStrategy.DEFAULT, request=None, response=None,
                 update=None, updates=None, error=None, params=None):
        self.strategy = strategy
        self.request = request
        self.response = response
        self.update = update
        self.updates = updates
        self.error = error
        self.params = params


class PluginError(Exception):
    def __init__(self, message, plugin_id=None):
        super().__init__(message)
        self.plugin_id = plugin_id


class _SendParams:
    def __init__(self, message, peer=0):
        self.message = message
        self.peer = peer
        self.replyToMsg = None
        self.replyToTopMsg = None
        self.entities = None


class _SettingItem:
    def __init__(self, kind, key="", text="", subtext="", default=None, items=None,
                 hint="", multiline=False, max_length=256, icon=None,
                 accent=False, red=False, on_change=None, on_click=None,
                 on_long_click=None, create_sub_fragment=None, link_alias=None):
        self.type = kind
        self.kind = kind
        self.key = key or ""
        self.text = text or ""
        self.subtext = subtext or ""
        self.default = default
        self.items = list(items) if items else []
        self.hint = hint or ""
        self.multiline = bool(multiline)
        self.max_length = int(max_length) if max_length else 256
        self.icon = icon or ""
        self.accent = bool(accent)
        self.red = bool(red)
        self.on_change = on_change
        self.on_click = on_click
        self.on_long_click = on_long_click
        self.create_sub_fragment = create_sub_fragment
        self.link_alias = link_alias


class _MethodHook:
    def before_hooked_method(self, param):
        pass

    def after_hooked_method(self, param):
        pass


class _MethodReplacement(_MethodHook):
    def replace_hooked_method(self, param):
        pass


class _HookFilter:
    RESULT_NOT_NULL = "RESULT_NOT_NULL"
    RESULT_NULL = "RESULT_NULL"
    RESULT_TRUE = "RESULT_TRUE"
    RESULT_FALSE = "RESULT_FALSE"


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
    def __init__(self, menu_type="", text="", on_click=None, icon="", subtext="",
                 priority=0, condition=None):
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


def _safe_log(msg):
    text = str(msg)
    fl = _jclass_safe("org.telegram.messenger.FileLog")
    if fl is not None:
        try:
            fl.d(f"[RGPlugin] {text}")
            return
        except Exception:
            pass
    print(f"[RGPlugin] {text}")


def _run_on_ui_thread(func, delay=0):
    au = _jclass_safe("org.telegram.messenger.AndroidUtilities")
    if au is not None:
        try:
            r = _make_runnable(func)
            if delay:
                au.runOnUIThread(r, int(delay))
            else:
                au.runOnUIThread(r)
            return r
        except Exception:
            pass
    try:
        func()
    except Exception as exc:
        _safe_log(f"run_on_ui_thread fallback error: {exc}")
    return None


def _make_runnable(fn):
    try:
        from java import dynamic_proxy
        from java.lang import Runnable

        class _PyRunnable(dynamic_proxy(Runnable)):
            def __init__(self, cb):
                super().__init__()
                self._cb = cb

            def run(self):
                try:
                    self._cb()
                except Exception:
                    _safe_log(traceback.format_exc())

        return _PyRunnable(fn)
    except Exception:
        return fn


def _load_settings_disk():
    global _SETTINGS_CACHE
    with _LOCK:
        if not _SETTINGS_PATH or not os.path.exists(_SETTINGS_PATH):
            return
        try:
            with open(_SETTINGS_PATH, "r", encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, dict):
                _SETTINGS_CACHE = data
        except Exception as exc:
            _safe_log(f"Settings load error: {exc}")


def _save_settings_disk():
    with _LOCK:
        if not _SETTINGS_PATH:
            return False
        tmp = None
        try:
            directory = os.path.dirname(_SETTINGS_PATH)
            os.makedirs(directory, exist_ok=True)
            with tempfile.NamedTemporaryFile(
                mode="w", encoding="utf-8", dir=directory,
                prefix=".plugin_settings.", suffix=".tmp", delete=False
            ) as f:
                tmp = f.name
                json.dump(_SETTINGS_CACHE, f, ensure_ascii=False, indent=2)
                f.flush()
            os.replace(tmp, _SETTINGS_PATH)
            tmp = None
            return True
        except Exception as exc:
            _safe_log(f"Settings save error: {exc}")
            return False
        finally:
            if tmp and os.path.exists(tmp):
                try:
                    os.remove(tmp)
                except Exception:
                    pass


def _ps_get_setting(plugin_id, key, default=None):
    with _LOCK:
        bag = _SETTINGS_CACHE.get(plugin_id, {})
        if key not in bag:
            return default
        return copy.deepcopy(bag[key])


def _ps_set_setting(plugin_id, key, value):
    with _LOCK:
        bag = dict(_SETTINGS_CACHE.get(plugin_id, {}))
        bag[key] = copy.deepcopy(value)
        _SETTINGS_CACHE[plugin_id] = bag
        _save_settings_disk()


def _ps_clear_settings(plugin_id):
    with _LOCK:
        if plugin_id in _SETTINGS_CACHE:
            _SETTINGS_CACHE.pop(plugin_id, None)
            _save_settings_disk()


def _ps_get_all_settings(plugin_id):
    with _LOCK:
        return copy.deepcopy(_SETTINGS_CACHE.get(plugin_id, {}))


def _ps_set_all_settings(plugin_id, settings):
    with _LOCK:
        _SETTINGS_CACHE[plugin_id] = copy.deepcopy(dict(settings or {}))
        _save_settings_disk()


class _BasePlugin:
    id = ""
    name = ""
    description = ""
    author = ""
    version = ""
    min_version = ""

    def __init__(self):
        self._plugin_id = getattr(self, "id", "") or ""
        self._settings_store = {}
        self._hooks = []
        self._menu_items = []
        self.enabled = True

    def get_setting(self, key, default=None):
        pid = self._plugin_id or self.id
        if pid:
            with _LOCK:
                bag = _SETTINGS_CACHE.get(pid)
                if isinstance(bag, dict) and key in bag:
                    return copy.deepcopy(bag[key])
        return self._settings_store.get(key, default)

    def set_setting(self, key, value, reload_settings=False):
        self._settings_store[key] = value
        pid = self._plugin_id or self.id
        if pid:
            _ps_set_setting(pid, key, value)

    def get_all_settings(self):
        pid = self._plugin_id or self.id
        if pid:
            return _ps_get_all_settings(pid)
        return dict(self._settings_store)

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

    def on_update_hook(self, account, update_name, update):
        return HookResult()

    def add_on_send_message_hook(self, priority=0):
        pass

    def add_hook(self, name, match_substring=False, priority=0):
        self._hooks.append((name, match_substring, priority))

    def add_menu_item(self, item):
        self._menu_items.append(item)

    def remove_menu_item(self, item_id):
        pass

    def hook_method(self, *args, **kwargs):
        return None

    def unhook_method(self, *args, **kwargs):
        pass

    def unhook_all_methods(self):
        pass

    def log(self, message):
        pid = self._plugin_id or self.id or "plugin"
        _safe_log(f"[{pid}] {message}")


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
        "HookFilter": _HookFilter,
        "PluginError": PluginError,
        "AppEvent": AppEvent,
        "MenuItemData": MenuItemData,
        "MenuItemType": MenuItemType,
        "MethodHook": _MethodHook,
        "MethodReplacement": _MethodReplacement,
        "XposedHook": _MethodHook,
    })

    plugin_settings_mod = _make_module("plugin_settings", {
        "get_setting": _ps_get_setting,
        "set_setting": _ps_set_setting,
        "clear_settings": _ps_clear_settings,
        "get_all_settings": _ps_get_all_settings,
        "set_all_settings": _ps_set_all_settings,
    })

    ui_pkg = _make_module("ui", {})
    ui_settings_mod = _make_module("ui.settings", {
        "Header": lambda text="": _SettingItem("header", text=text),
        "Divider": lambda text="": _SettingItem("divider", text=text),
        "Switch": lambda key="", text="", default=False, subtext="", icon=None,
                         on_change=None, on_long_click=None, link_alias=None, **kw:
            _SettingItem("switch", key=key, text=text, default=bool(default),
                         subtext=subtext, icon=icon, on_change=on_change,
                         on_long_click=on_long_click, link_alias=link_alias),
        "Input": lambda key="", text="", default="", subtext="", icon=None,
                        on_change=None, on_long_click=None, link_alias=None, **kw:
            _SettingItem("input", key=key, text=text, default="" if default is None else str(default),
                         subtext=subtext, icon=icon, on_change=on_change,
                         on_long_click=on_long_click, link_alias=link_alias),
        "EditText": lambda key="", hint="", default="", multiline=False, max_length=256,
                           mask=None, on_change=None, **kw:
            _SettingItem("edit_text", key=key, text=hint, hint=hint,
                         default="" if default is None else str(default),
                         multiline=multiline, max_length=max_length, on_change=on_change),
        "Selector": lambda key="", text="", default=0, items=None, icon=None,
                           on_change=None, on_long_click=None, link_alias=None, **kw:
            _SettingItem("selector", key=key, text=text, default=int(default or 0),
                         items=items or [], icon=icon, on_change=on_change,
                         on_long_click=on_long_click, link_alias=link_alias),
        "Text": lambda text="", subtext="", icon=None, accent=False, red=False,
                       on_click=None, create_sub_fragment=None, on_long_click=None,
                       link_alias=None, **kw:
            _SettingItem("text", text=text, subtext=subtext, icon=icon,
                         accent=accent, red=red, on_click=on_click,
                         create_sub_fragment=create_sub_fragment,
                         on_long_click=on_long_click, link_alias=link_alias),
    })

    def _get_last_fragment():
        la = _jclass_safe("org.telegram.ui.LaunchActivity")
        if la is not None:
            try:
                return la.getSafeLastFragment()
            except Exception:
                pass
        return None

    class _BulletinHelper:
        DURATION_SHORT = 1500
        DURATION_LONG = 2750
        DURATION_PROLONG = 5000

        @classmethod
        def _factory(cls, fragment=None):
            bf = _jclass_safe("org.telegram.ui.Components.BulletinFactory")
            if bf is None:
                return None, None
            frag = fragment or _get_last_fragment()
            if frag is not None:
                try:
                    return bf.of(frag), frag.getResourceProvider()
                except Exception:
                    pass
            try:
                return bf.global_(), None
            except Exception:
                return None, None

        @classmethod
        def show_info(cls, message, fragment=None):
            def _t():
                f, _ = cls._factory(fragment)
                r_cls = _jclass_safe("org.telegram.messenger.R")
                if f is not None and r_cls is not None:
                    f.createSimpleBulletin(r_cls.raw.info, str(message)).show()
                else:
                    _safe_log(f"[bulletin:info] {message}")
            _run_on_ui_thread(_t)

        @classmethod
        def show_error(cls, message, fragment=None):
            def _t():
                f, _ = cls._factory(fragment)
                if f is not None:
                    f.createErrorBulletin(str(message)).show()
                else:
                    _safe_log(f"[bulletin:error] {message}")
            _run_on_ui_thread(_t)

        @classmethod
        def show_success(cls, message, fragment=None):
            def _t():
                f, _ = cls._factory(fragment)
                if f is not None:
                    f.createSuccessBulletin(str(message)).show()
                else:
                    _safe_log(f"[bulletin:ok] {message}")
            _run_on_ui_thread(_t)

        @classmethod
        def show_simple(cls, text, icon_res_id, fragment=None):
            def _t():
                f, _ = cls._factory(fragment)
                if f is not None:
                    f.createSimpleBulletin(int(icon_res_id), str(text)).show()
            _run_on_ui_thread(_t)

        @classmethod
        def show_two_line(cls, title, subtitle, icon_res_id, fragment=None):
            def _t():
                f, _ = cls._factory(fragment)
                if f is not None:
                    f.createSimpleBulletin(int(icon_res_id), str(title), str(subtitle)).show()
            _run_on_ui_thread(_t)

        @classmethod
        def show_with_button(cls, text, icon_res_id, button_text, on_click,
                             fragment=None, duration=5000):
            def _t():
                f, _ = cls._factory(fragment)
                if f is not None:
                    f.createSimpleBulletin(
                        int(icon_res_id), str(text), str(button_text),
                        int(duration), _make_runnable(on_click) if on_click else None
                    ).show()
            _run_on_ui_thread(_t)

        @classmethod
        def show_undo(cls, text, on_undo, on_action=None, subtitle=None, fragment=None):
            def _t():
                f, _ = cls._factory(fragment)
                if f is not None:
                    u = _make_runnable(on_undo)
                    a = _make_runnable(on_action) if on_action else None
                    if subtitle:
                        f.createUndoBulletin(str(text), str(subtitle), u, a).show()
                    else:
                        f.createUndoBulletin(str(text), u, a).show()
            _run_on_ui_thread(_t)

        @classmethod
        def show_copied_to_clipboard(cls, message=None, fragment=None):
            def _t():
                f, prov = cls._factory(fragment)
                if f is not None:
                    txt = message if message is not None else "Copied"
                    f.createCopyBulletin(str(txt), prov).show()
            _run_on_ui_thread(_t)

        @classmethod
        def show_link_copied(cls, is_private_link_info=False, fragment=None):
            def _t():
                f, _ = cls._factory(fragment)
                if f is not None:
                    f.createCopyLinkBulletin(bool(is_private_link_info)).show()
            _run_on_ui_thread(_t)

        @classmethod
        def show_file_saved_to_gallery(cls, is_video=False, amount=1, fragment=None):
            def _t():
                f, prov = cls._factory(fragment)
                bf = _jclass_safe("org.telegram.ui.Components.BulletinFactory")
                if f is not None and bf is not None:
                    ft = (bf.FileType.VIDEOS if amount > 1 else bf.FileType.VIDEO) if is_video \
                        else (bf.FileType.PHOTOS if amount > 1 else bf.FileType.PHOTO)
                    f.createDownloadBulletin(ft, int(amount), prov).show()
            _run_on_ui_thread(_t)

        @classmethod
        def show_file_saved_to_downloads(cls, file_type_enum_name="UNKNOWN", amount=1, fragment=None):
            def _t():
                f, prov = cls._factory(fragment)
                bf = _jclass_safe("org.telegram.ui.Components.BulletinFactory")
                if f is not None and bf is not None:
                    ft = getattr(bf.FileType, str(file_type_enum_name).upper(), bf.FileType.UNKNOWN)
                    f.createDownloadBulletin(ft, int(amount), prov).show()
            _run_on_ui_thread(_t)

    class _AlertDialogBuilder:
        ALERT_TYPE_MESSAGE = 0
        ALERT_TYPE_LOADING = 2
        ALERT_TYPE_SPINNER = 3
        BUTTON_POSITIVE = -1
        BUTTON_NEGATIVE = -2
        BUTTON_NEUTRAL = -3

        def __init__(self, context, progress_style=0, resources_provider=None):
            ad = _jclass_safe("org.telegram.ui.ActionBar.AlertDialog")
            self._context = context
            self._builder = ad.Builder(context, progress_style, resources_provider) if ad else None
            self._dialog = None
            self._red = []

        def set_title(self, title):
            if self._builder:
                self._builder.setTitle(str(title))
            return self

        def set_message(self, message):
            if self._builder:
                self._builder.setMessage(str(message))
            return self

        def _btn_proxy(self, listener):
            if not listener:
                return None
            from java import dynamic_proxy
            ad = _jclass_safe("org.telegram.ui.ActionBar.AlertDialog")
            owner = self

            class _P(dynamic_proxy(ad.OnButtonClickListener)):
                def onClick(self, _d, which):
                    try:
                        listener(owner, which)
                    except Exception:
                        _safe_log(traceback.format_exc())

            return _P()

        def set_positive_button(self, text, listener=None):
            if self._builder:
                self._builder.setPositiveButton(str(text), self._btn_proxy(listener))
            return self

        def set_negative_button(self, text, listener=None):
            if self._builder:
                self._builder.setNegativeButton(str(text), self._btn_proxy(listener))
            return self

        def set_neutral_button(self, text, listener=None):
            if self._builder:
                self._builder.setNeutralButton(str(text), self._btn_proxy(listener))
            return self

        def make_button_red(self, button_type):
            if button_type not in self._red:
                self._red.append(button_type)
            return self

        def set_view(self, view, height=-2):
            if self._builder:
                self._builder.setView(view, height)
            return self

        def set_items(self, items, listener=None, icons=None):
            if not self._builder:
                return self
            from java import dynamic_proxy
            di = _jclass_safe("android.content.DialogInterface")
            owner = self
            cb = None
            if listener and di is not None:
                class _I(dynamic_proxy(di.OnClickListener)):
                    def onClick(self, _d, which):
                        try:
                            listener(owner, which)
                        except Exception:
                            _safe_log(traceback.format_exc())
                cb = _I()
            if icons:
                self._builder.setItems(list(items), list(icons), cb)
            else:
                self._builder.setItems(list(items), cb)
            return self

        def create(self):
            if self._builder:
                self._dialog = self._builder.create()
            return self

        def show(self):
            if self._dialog is None and self._builder:
                self._dialog = self._builder.create()
            if self._dialog is not None:
                self._dialog.show()
                theme = _jclass_safe("org.telegram.ui.ActionBar.Theme")
                if theme is not None:
                    red_color = theme.getColor(theme.key_text_RedBold)
                    for btn_type in self._red:
                        try:
                            btn = self._dialog.getButton(btn_type)
                            if btn is not None:
                                btn.setTextColor(red_color)
                        except Exception:
                            pass
            return self

        def dismiss(self):
            if self._dialog is not None:
                try:
                    self._dialog.dismiss()
                except Exception:
                    pass

    ui_bulletin_mod = _make_module("ui.bulletin", {"BulletinHelper": _BulletinHelper})
    ui_alert_mod = _make_module("ui.alert", {"AlertDialogBuilder": _AlertDialogBuilder})
    ui_pkg.settings = ui_settings_mod
    ui_pkg.bulletin = ui_bulletin_mod
    ui_pkg.alert = ui_alert_mod

    def _copy_to_clipboard(text):
        au = _jclass_safe("org.telegram.messenger.AndroidUtilities")
        if au is not None and au.addToClipboard(str(text)):
            _BulletinHelper.show_copied_to_clipboard()

    def _make_click_listener(fn):
        try:
            from java import dynamic_proxy
            view_cls = _jclass_safe("android.view.View")

            class _L(dynamic_proxy(view_cls.OnClickListener)):
                def onClick(self, v):
                    try:
                        fn(v)
                    except Exception:
                        _safe_log(traceback.format_exc())

            return _L()
        except Exception:
            return None

    def _make_long_click_listener(fn):
        try:
            from java import dynamic_proxy
            view_cls = _jclass_safe("android.view.View")

            class _L(dynamic_proxy(view_cls.OnLongClickListener)):
                def onLongClick(self, v):
                    try:
                        res = fn(v)
                        return True if res is None else bool(res)
                    except Exception:
                        _safe_log(traceback.format_exc())
                        return False

            return _L()
        except Exception:
            return None

    android_utils_mod = _make_module("android_utils", {
        "log": _safe_log,
        "run_on_ui_thread": _run_on_ui_thread,
        "copy_to_clipboard": _copy_to_clipboard,
        "R": _make_runnable,
        "OnClickListener": _make_click_listener,
        "OnLongClickListener": _make_long_click_listener,
    })

    def _get_selected_account():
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
            return cls.getInstance(_get_selected_account() if account is None else int(account))
        except Exception:
            return None

    def _getter(method_name):
        def _fn(account=None):
            ai = _get_account_instance(account)
            if ai is None:
                return None
            try:
                return getattr(ai, method_name)()
            except Exception:
                return None
        return _fn

    def _run_on_queue(fn, queue_name="globalQueue", delay=0):
        utils = _jclass_safe("org.telegram.messenger.Utilities")
        if utils is not None:
            try:
                q = getattr(utils, queue_name, None) or getattr(utils, "globalQueue", None)
                if q is not None:
                    r = _make_runnable(fn)
                    if delay:
                        q.postRunnable(r, int(delay))
                    else:
                        q.postRunnable(r)
                    return r
            except Exception:
                pass
        t = threading.Timer(max(0, delay) / 1000.0, fn) if delay else threading.Thread(target=fn, daemon=True)
        t.daemon = True
        t.start()
        return t

    def _send_request(request, fn, account=None):
        mgr = _getter("getConnectionsManager")(account)
        if mgr is None:
            return 0
        try:
            from java import dynamic_proxy
            rd = _jclass_safe("org.telegram.tgnet.RequestDelegate")

            class _CB(dynamic_proxy(rd)):
                def run(self, response, error):
                    try:
                        fn(response, error)
                    except Exception:
                        _safe_log(traceback.format_exc())

            return mgr.sendRequest(request, _CB())
        except Exception as exc:
            _safe_log(f"send_request error: {exc}")
            return 0

    def _send_message(params_dict, parse_mode=None, account=None):
        helper = _getter("getSendMessagesHelper")(account)
        helper_cls = _jclass_safe("org.telegram.messenger.SendMessagesHelper")
        if helper is None or helper_cls is None:
            return
        try:
            mp = helper_cls.SendMessageParams()
            for k, v in (params_dict or {}).items():
                try:
                    setattr(mp, k, v)
                except Exception:
                    pass
            _run_on_ui_thread(lambda: helper.sendMessage(mp))
        except Exception as exc:
            _safe_log(f"send_message error: {exc}")

    client_utils_mod = _make_module("client_utils", {
        "STAGE_QUEUE": "stageQueue",
        "GLOBAL_QUEUE": "globalQueue",
        "CACHE_CLEAR_QUEUE": "cacheClearQueue",
        "SEARCH_QUEUE": "searchQueue",
        "PHONE_BOOK_QUEUE": "phoneBookQueue",
        "THEME_QUEUE": "themeQueue",
        "EXTERNAL_NETWORK_QUEUE": "externalNetworkQueue",
        "PLUGINS_QUEUE": "globalQueue",
        "run_on_queue": _run_on_queue,
        "get_selected_account": _get_selected_account,
        "get_account_instance": _get_account_instance,
        "get_messages_controller": _getter("getMessagesController"),
        "get_contacts_controller": _getter("getContactsController"),
        "get_media_data_controller": _getter("getMediaDataController"),
        "get_connections_manager": _getter("getConnectionsManager"),
        "get_location_controller": _getter("getLocationController"),
        "get_notifications_controller": _getter("getNotificationsController"),
        "get_messages_storage": _getter("getMessagesStorage"),
        "get_send_messages_helper": _getter("getSendMessagesHelper"),
        "get_file_loader": _getter("getFileLoader"),
        "get_secret_chat_helper": _getter("getSecretChatHelper"),
        "get_download_controller": _getter("getDownloadController"),
        "get_notifications_settings": _getter("getNotificationsSettings"),
        "get_notification_center": _getter("getNotificationCenter"),
        "get_user_config": _getter("getUserConfig"),
        "get_media_controller": lambda: (_jclass_safe("org.telegram.messenger.MediaController").getInstance()
                                         if _jclass_safe("org.telegram.messenger.MediaController") else None),
        "get_last_fragment": _get_last_fragment,
        "send_request": _send_request,
        "send_message": _send_message,
    })

    def _find_class(name):
        if not isinstance(name, str):
            return None
        return _jclass_safe(name)

    def _find_declared_field(jcls, field_name):
        cur = jcls
        while cur is not None:
            try:
                return cur.getDeclaredField(field_name)
            except Exception:
                try:
                    cur = cur.getSuperclass()
                except Exception:
                    break
        return None

    def _get_private_field(obj, field_name):
        if obj is None or not isinstance(field_name, str):
            return None
        try:
            f = _find_declared_field(obj.getClass(), field_name)
            if f is None:
                return None
            f.setAccessible(True)
            return f.get(obj)
        except Exception:
            return None

    def _set_private_field(obj, field_name, value):
        if obj is None or not isinstance(field_name, str):
            return False
        try:
            f = _find_declared_field(obj.getClass(), field_name)
            if f is None:
                return False
            f.setAccessible(True)
            f.set(obj, value)
            return True
        except Exception:
            return False

    def _get_static_private_field(clazz, field_name):
        try:
            jcls = clazz.getClass() if hasattr(clazz, "getClass") else clazz
            f = _find_declared_field(jcls, field_name)
            if f is None:
                return None
            f.setAccessible(True)
            return f.get(None)
        except Exception:
            return None

    def _set_static_private_field(clazz, field_name, value):
        try:
            jcls = clazz.getClass() if hasattr(clazz, "getClass") else clazz
            f = _find_declared_field(jcls, field_name)
            if f is None:
                return False
            f.setAccessible(True)
            f.set(None, value)
            return True
        except Exception:
            return False

    def _get_method(clazz, method_name, *param_types):
        try:
            jcls = clazz.getClass() if hasattr(clazz, "getClass") else clazz
            cur = jcls
            while cur is not None:
                try:
                    m = cur.getDeclaredMethod(method_name, *param_types)
                    m.setAccessible(True)
                    return m
                except Exception:
                    cur = cur.getSuperclass()
        except Exception:
            pass
        return None

    hook_utils_mod = _make_module("hook_utils", {
        "find_class": _find_class,
        "java_class": _find_class,
        "get_method": _get_method,
        "get_private_field": _get_private_field,
        "set_private_field": _set_private_field,
        "get_static_private_field": _get_static_private_field,
        "set_static_private_field": _set_static_private_field,
    })

    log_utils_mod = _make_module("log_utils", {
        "dump": lambda obj: repr(obj),
        "Logger": type("Logger", (), {
            "info": lambda self, m: _safe_log(m),
            "warn": lambda self, m: _safe_log(f"WARN: {m}"),
            "error": lambda self, m: _safe_log(f"ERROR: {m}"),
            "debug": lambda self, m: _safe_log(m),
        }),
    })

    file_utils_mod = _make_module("file_utils", {
        "read_file": lambda path: open(path, "r", encoding="utf-8").read(),
        "write_file": lambda path, data: open(path, "w", encoding="utf-8").write(data),
    })

    for mod_name, mod in (
        ("base_plugin", base_plugin_mod),
        ("plugin_settings", plugin_settings_mod),
        ("ui", ui_pkg),
        ("ui.settings", ui_settings_mod),
        ("ui.bulletin", ui_bulletin_mod),
        ("ui.alert", ui_alert_mod),
        ("android_utils", android_utils_mod),
        ("client_utils", client_utils_mod),
        ("hook_utils", hook_utils_mod),
        ("log_utils", log_utils_mod),
        ("file_utils", file_utils_mod),
    ):
        sys.modules.setdefault(mod_name, mod)


def init_storage(plugins_dir):
    global _SETTINGS_PATH
    with _LOCK:
        os.makedirs(plugins_dir, exist_ok=True)
        _SETTINGS_PATH = os.path.join(plugins_dir, "plugin_settings.json")
        _load_settings_disk()
    _install_shims()
    return True


def _load_or_get(plugin_id, source_code, settings_dict=None):
    _install_shims()
    code_hash = hash(source_code)
    entry = _PLUGINS.get(plugin_id)
    if entry is not None and entry["hash"] == code_hash:
        inst = entry["instance"]
        if settings_dict is not None:
            inst._settings_store = dict(settings_dict)
            if isinstance(settings_dict, dict) and settings_dict:
                merged = dict(_SETTINGS_CACHE.get(plugin_id, {}))
                merged.update(settings_dict)
                _SETTINGS_CACHE[plugin_id] = merged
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
    inst._plugin_id = plugin_id
    if not getattr(inst, "id", ""):
        inst.id = plugin_id
    if settings_dict is not None:
        inst._settings_store = dict(settings_dict)
        if settings_dict:
            merged = dict(_SETTINGS_CACHE.get(plugin_id, {}))
            merged.update(settings_dict)
            _SETTINGS_CACHE[plugin_id] = merged
    try:
        inst.on_plugin_load()
    except Exception:
        _safe_log(f"[{plugin_id}] on_plugin_load error:\n{traceback.format_exc()}")
    _PLUGINS[plugin_id] = {"hash": code_hash, "instance": inst, "schema_items": []}
    return inst


def _merge_settings(plugin_id, settings_json):
    parsed = json.loads(settings_json) if settings_json else {}
    if not isinstance(parsed, dict):
        parsed = {}
    return parsed


def load_plugin(plugin_id, source_code, settings_json=""):
    with _LOCK:
        try:
            inst = _load_or_get(plugin_id, source_code, _merge_settings(plugin_id, settings_json))
            return ["ok" if inst is not None else "no_class", ""]
        except Exception as exc:
            return ["error", f"{type(exc).__name__}: {exc}"]


def unload_plugin(plugin_id):
    with _LOCK:
        entry = _PLUGINS.pop(plugin_id, None)
        if entry is None:
            return True
        try:
            entry["instance"].on_plugin_unload()
        except Exception:
            _safe_log(f"[{plugin_id}] on_plugin_unload error:\n{traceback.format_exc()}")
        return True


def dispatch_app_event(event_name):
    with _LOCK:
        for pid, entry in list(_PLUGINS.items()):
            try:
                entry["instance"].on_app_event(str(event_name))
            except Exception:
                _safe_log(f"[{pid}] on_app_event({event_name}) error:\n{traceback.format_exc()}")
    return True


def get_plugin_settings_schema(plugin_id, source_code, settings_json=""):
    with _LOCK:
        try:
            settings = _merge_settings(plugin_id, settings_json)
            inst = _load_or_get(plugin_id, source_code, settings)
            if inst is None:
                return "[]"
            raw_items = inst.create_settings() or []
            _PLUGINS[plugin_id]["schema_items"] = list(raw_items)
            out = []
            for idx, item in enumerate(raw_items):
                if item is None:
                    continue
                kind = getattr(item, "type", getattr(item, "kind", ""))
                key = getattr(item, "key", "") or ""
                default = getattr(item, "default", None)
                current = inst.get_setting(key, default) if key else default
                out.append({
                    "index": idx,
                    "kind": str(kind),
                    "key": str(key),
                    "text": str(getattr(item, "text", "") or ""),
                    "subtext": str(getattr(item, "subtext", "") or ""),
                    "hint": str(getattr(item, "hint", "") or ""),
                    "default": "" if default is None else str(default),
                    "value": "" if current is None else str(current),
                    "items": [str(x) for x in (getattr(item, "items", None) or [])],
                    "icon": str(getattr(item, "icon", "") or ""),
                    "accent": bool(getattr(item, "accent", False)),
                    "red": bool(getattr(item, "red", False)),
                    "multiline": bool(getattr(item, "multiline", False)),
                    "max_length": int(getattr(item, "max_length", 256) or 256),
                    "has_click": callable(getattr(item, "on_click", None)),
                })
            return json.dumps(out, ensure_ascii=False)
        except Exception as exc:
            _safe_log(f"[{plugin_id}] create_settings error:\n{traceback.format_exc()}")
            return json.dumps([{"index": 0, "kind": "divider", "key": "", "text": f"Ошибка create_settings: {exc}"}], ensure_ascii=False)


def apply_plugin_setting_change(plugin_id, source_code, settings_json, key, value_str):
    with _LOCK:
        try:
            settings = _merge_settings(plugin_id, settings_json)
            inst = _load_or_get(plugin_id, source_code, settings)
            if inst is None:
                return ["error", "plugin not loaded"]
            entry = _PLUGINS.get(plugin_id)
            schema_items = entry["schema_items"] if entry else []
            if not schema_items:
                try:
                    schema_items = list(inst.create_settings() or [])
                    if entry:
                        entry["schema_items"] = schema_items
                except Exception:
                    schema_items = []
            typed_val = value_str
            target_item = None
            for it in schema_items:
                if getattr(it, "key", None) == key:
                    target_item = it
                    break
            if target_item is not None:
                kind = getattr(target_item, "type", "")
                if kind == "switch":
                    typed_val = str(value_str).lower() in ("true", "1", "yes", "on")
                elif kind == "selector":
                    try:
                        typed_val = int(value_str)
                    except Exception:
                        typed_val = 0
            inst.set_setting(key, typed_val)
            cb = getattr(target_item, "on_change", None) if target_item is not None else None
            if callable(cb):
                cb(typed_val)
            return ["ok", ""]
        except Exception as exc:
            _safe_log(f"[{plugin_id}] on_change({key}) error:\n{traceback.format_exc()}")
            return ["error", f"{type(exc).__name__}: {exc}"]


def invoke_plugin_text_click(plugin_id, source_code, settings_json, item_index):
    with _LOCK:
        try:
            settings = _merge_settings(plugin_id, settings_json)
            inst = _load_or_get(plugin_id, source_code, settings)
            if inst is None:
                return ["error", "plugin not loaded"]
            entry = _PLUGINS.get(plugin_id)
            schema_items = entry["schema_items"] if entry else []
            if not schema_items:
                schema_items = list(inst.create_settings() or [])
                if entry:
                    entry["schema_items"] = schema_items
            idx = int(item_index)
            if 0 <= idx < len(schema_items):
                cb = getattr(schema_items[idx], "on_click", None)
                if callable(cb):
                    cb(None)
            return ["ok", ""]
        except Exception as exc:
            _safe_log(f"[{plugin_id}] on_click({item_index}) error:\n{traceback.format_exc()}")
            return ["error", f"{type(exc).__name__}: {exc}"]


def clear_plugin_settings(plugin_id):
    _ps_clear_settings(plugin_id)
    with _LOCK:
        entry = _PLUGINS.get(plugin_id)
        if entry is not None:
            entry["instance"]._settings_store = {}
    return True


def _get_selected_account():
    uc = _jclass_safe("org.telegram.messenger.UserConfig")
    if uc is not None:
        try:
            return int(uc.selectedAccount)
        except Exception:
            pass
    return 0


def run_send_hook(plugin_id, source_code, settings_json, message):
    """Execute on_send_message_hook for a single plugin in CPython 3.11.

    Returns [status, result_text, error_message] where status is:
    "default" | "modified" | "cancelled" | "error"
    """
    with _LOCK:
        try:
            settings = _merge_settings(plugin_id, settings_json)
            inst = _load_or_get(plugin_id, source_code, settings)
            if inst is None:
                return ["default", message, ""]
            params = _SendParams(message)
            result = inst.on_send_message_hook(_get_selected_account(), params)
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
