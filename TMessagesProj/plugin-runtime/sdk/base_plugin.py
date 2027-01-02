# This is the source code of the exteraGram plugins SDK.
#
# We do not and cannot prevent the use of our code,
# but be respectful and credit the original author.
#
# Copyright @exteraGram, 2022-2026
#
# Licensed under the GNU GPL v. 3 or later, with the additional terms
# in ADDITIONAL_TERMS.md at the root of the repository.
# RustGram adaptation for isolated processes. See plugin-runtime/licenses/EXTERAGRAM_TERMS.md.

from dataclasses import dataclass
from plugin_settings import _current
from enum import Enum
from threading import Event, Lock
from typing import Any, Callable, Optional, Dict, List

@dataclass
class PluginMetadata:
    id: str
    name: str
    description: str
    author: str
    version: str
    icon: str
    min_version: str
    requirements: List[str]
    sdk_version: str = ''
    app_version: str = ''
    category: str = ''


class HookStrategy(Enum):
    CANCEL = "CANCEL"
    MODIFY = "MODIFY"
    DEFAULT = "DEFAULT"
    MODIFY_FINAL = "MODIFY_FINAL"


class IntentHookType(Enum):
    BEFORE = 0
    AFTER = 1


@dataclass
class HookResult:
    strategy: HookStrategy = HookStrategy.DEFAULT
    request: Any = None
    response: Any = None
    update: Any = None
    updates: Any = None
    error: Any = None
    params: Any = None


class PluginError(Exception):
    plugin_id: Optional[str]

    def __init__(self, message: str, plugin_id: Optional[str] = None):
        super().__init__(message)
        self.plugin_id = plugin_id


class AppEvent(Enum):
    START = "app_start"
    STOP = "app_stop"
    PAUSE = "app_pause"
    RESUME = "app_resume"


class MenuItemType(Enum):
    MESSAGE_CONTEXT_MENU = "message_context_menu"
    DRAWER_MENU = "drawer_menu"
    MAIN_MENU = "main_menu"
    CHAT_ACTION_MENU = "chat_action_menu"
    PROFILE_ACTION_MENU = "profile_action_menu"


@dataclass
class MenuItemData:
    menu_type: MenuItemType
    text: str
    on_click: Callable[[Dict[str, Any]], None]
    item_id: Optional[str] = None
    icon: Optional[str] = None
    subtext: Optional[str] = None
    condition: Optional[str] = None
    priority: int = 0
    on_long_click: Optional[Callable[[Dict[str, Any]], None]] = None


# The host receives only typed event results and settings. No host objects cross the UID boundary.
Strategy = HookStrategy


class _Cleanup:
    # Isolated adaptation of extera_utils.lifecycle.ManagedCallback.cancel.
    def __init__(self, callback):
        if not callable(callback):
            raise TypeError("cleanup must be callable")
        self._callback = callback
        self._lock = Lock()

    @property
    def cancelled(self):
        with self._lock:
            return self._callback is None

    def cancel(self):
        with self._lock:
            callback, self._callback = self._callback, None
        if callback is not None:
            try:
                callback()
            except BaseException:
                pass  # Other cleanup handlers must still run.

    __call__ = cancel


class BasePlugin:
    def __new__(cls, *args, **kwargs):
        instance = super().__new__(cls)
        for key in ('id', 'name', 'description', 'version', 'author', 'icon', 'min_version',
                    'sdk_version', 'app_version', 'category'):
            setattr(instance, key, _current['meta'].get(key, ''))
        instance.enabled = True
        instance.initialized = False
        instance.requirements = list(_current['meta'].get('requirements', []))
        instance.stop_event = Event()
        instance.error_message = None
        instance._hooks = {}
        instance._menus = {}
        instance._cleanup = []
        instance._cleanup_lock = Lock()
        return instance

    def get_id(self) -> str:
        return self.id

    def get_name(self) -> str:
        return self.name

    def get_description(self) -> str:
        return self.description

    def get_version(self) -> str:
        return self.version

    def get_author(self) -> str:
        return self.author

    def get_icon(self) -> str:
        return self.icon

    def get_min_version(self) -> str:
        return self.min_version

    def get_category(self) -> str:
        return self.category

    def client(self, account: Optional[int] = None):
        from client_utils import get_client
        return get_client(account)

    def on_plugin_load(self):
        pass

    def _invoke_plugin_unload(self):
        self.on_plugin_unload()

    def on_plugin_unload(self):
        pass

    def create_settings(self) -> List[Any]:
        return []

    def on_app_event(self, event_type: AppEvent):
        pass

    def pre_request_hook(self, request_name: str, account: int, request: Any) -> HookResult:
        return HookResult()

    def post_request_hook(self, request_name: str, account: int, response: Any, error: Any) -> HookResult:
        return HookResult()

    def on_update_hook(self, update_name: str, account: int, update: Any) -> HookResult:
        return HookResult()

    def on_updates_hook(self, container_name: str, account: int, updates: Any) -> HookResult:
        return HookResult()

    def on_send_message_hook(self, account: int, params: Any) -> HookResult:
        return HookResult()

    def register_cleanup(self, cleanup):
        handle = _Cleanup(cleanup)
        with self._cleanup_lock:
            if not self.stop_event.is_set():
                self._cleanup.append(handle)
                return handle
        handle.cancel()
        return handle

    def _stop_cleanups(self):
        with self._cleanup_lock:
            self.stop_event.set()
            cleanups, self._cleanup = self._cleanup, []
        return reversed(cleanups)

    def add_hook(self, name: str, match_substring: bool = False, priority: int = 0):
        if not name or len(name) > 100 or len(self._hooks) >= 64:
            raise PluginError('hook limit')
        _current['routes_dirty'] = True
        self._hooks[name] = (bool(match_substring), int(priority))

    def add_on_send_message_hook(self, priority: int = 0):
        self.add_hook('send_message_hook', priority=priority)

    def remove_hook(self, name: str):
        _current['routes_dirty'] = True
        self._hooks.pop(name, None)

    def clear_hooks(self):
        _current['routes_dirty'] = True
        self._hooks.clear()

    def get_setting(self, key: str, default: Any = None) -> Any:
        import plugin_settings
        return plugin_settings.get_setting(self.id, key, default)

    def set_setting(self, key: str, value: Any, reload_settings: bool = False):
        import plugin_settings
        plugin_settings.set_setting(self.id, key, value, reload_settings)

    def reload_settings(self):
        _current['reload'] = True

    def export_settings(self):
        import plugin_settings
        return plugin_settings.get_all_settings(self.id)

    def import_settings(self, settings: dict, reload_settings: bool = True):
        import plugin_settings
        plugin_settings.set_all_settings(self.id, settings, reload_settings)

    def add_menu_item(self, menu_item_data: MenuItemData) -> Optional[str]:
        if len(self._menus) >= 24:
            raise PluginError('menu limit')
        if not menu_item_data.item_id:
            menu_item_data.item_id = next(str(i) for i in range(25) if str(i) not in self._menus)
        _current['routes_dirty'] = True
        self._menus[str(menu_item_data.item_id)] = menu_item_data
        return menu_item_data.item_id

    def remove_menu_item(self, item_id: str) -> bool:
        _current['routes_dirty'] = True
        return self._menus.pop(str(item_id), None) is not None

    def clear_menus(self):
        _current['routes_dirty'] = True
        self._menus.clear()

    @property
    def logger(self):
        from log_utils import _plugin_logger
        custom = self.__dict__.get('_custom_logger')
        return custom if custom is not None else _plugin_logger(self.id)

    @logger.setter
    def logger(self, value):
        self._custom_logger = value

    def log(self, message: str):
        self.logger.info(message)
