"""One plugin per interpreter and per isolated Android UID. No Python objects cross Binder."""
import json
import sys
from types import ModuleType, SimpleNamespace

import base_plugin
from base_plugin import AppEvent, BasePlugin, HookResult, HookStrategy
from client_utils import account_scope
from extera_utils.metadata_parser import get_metadata
from plugin_settings import _current

_instance = None
_page = None
_revision = 0


def _load(request, source):
    global _instance
    if _instance is not None:
        raise RuntimeError('already loaded')
    meta = get_metadata(source)
    if meta['id'] != request['id']:
        raise ValueError('changed source')
    _current.clear()
    _current.update(meta=meta, account=request['account'], event='load', peer=0, callbacks={},
                    sequence=0, schedule=[], settings=request.get('settings', {}))
    module = ModuleType('_rg_plugin')
    module.__file__ = meta['id'] + '.plugin'
    for name in ('BasePlugin', 'HookResult', 'HookStrategy', 'Strategy', 'AppEvent',
                 'MenuItemType', 'MenuItemData', 'PluginError'):
        setattr(module, name, getattr(base_plugin, name))
    sys.modules[module.__name__] = module
    try:
        exec(compile(source, module.__file__, 'exec', dont_inherit=True), vars(module))
        classes = {cls for cls in vars(module).values() if isinstance(cls, type)
                   and cls is not BasePlugin and issubclass(cls, BasePlugin)
                   and cls.__module__ in ('_rg_plugin', meta['name'])}
        # Some SDK plugins factor out an internal helper base class.
        candidates = [cls for cls in classes if not any(cls != c and issubclass(c, cls) for c in classes)]
        if len(candidates) != 1:
            raise TypeError('one plugin class required')
        _instance = candidates[0]()
        _instance.on_plugin_load()
        _instance.initialized = True
    except BaseException:
        try:
            _unload()
        except BaseException:
            pass  # Report the original load error.
        raise


def _unload():
    global _instance, _page
    plugin, _instance, _page = _instance, None, None
    try:
        if plugin is not None:
            plugin.enabled = False
            plugin.stop_event.set()
            plugin._invoke_plugin_unload()
    finally:
        if plugin is not None:
            plugin.initialized = False
        for fn in reversed(plugin._cleanup if plugin is not None else ()):
            try:
                fn()
            except BaseException:
                pass
        sys.modules.pop('_rg_plugin', None)
        _current['callbacks'].clear()
        logger = sys.modules.get('log_utils')
        if logger is not None:
            logger._reset_plugin_logger(_current['meta']['id'])


def _rows(path):
    global _page, _revision
    if len(path) > 8:
        raise IndexError('page depth')
    items = _instance.create_settings() or []
    for index in path:
        if not 0 <= index < len(items):
            raise IndexError('page')
        items = items[index].create_sub_fragment()
    if len(items) > 128:
        raise ValueError('too many rows')
    rows = []
    for item in items:
        row = {k: getattr(item, k) for k in ('type', 'key', 'text', 'subtext', 'hint', 'items',
               'icon', 'accent', 'red', 'multiline', 'max_length', 'link_alias')
               if getattr(item, k, None) is not None}
        if hasattr(item, 'default'):
            row['value'] = _instance.get_setting(item.key, item.default)
        for key in ('on_click', 'on_long_click', 'create_sub_fragment'):
            if callable(getattr(item, key, None)):
                row[key] = True
        rows.append(row)
    _revision += 1
    _page = (path, items)
    return {'rows': rows, 'revision': _revision}


def _settings(req):
    path = req.get('path', [])
    if req['op'] == 'settings':
        return _rows(path)
    if not _page or path != _page[0] or _revision != req['revision']:
        # The list changed, e.g. a timer rebuilt it while a dialog was open.
        return _rows(path)
    item = _page[1][req['index']]
    if req['op'] == 'click':
        fn = item.on_long_click if req.get('long') else item.on_click
        if fn:
            fn(None)
    else:
        value = req['value']
        if item.type == 'switch':
            valid = type(value) is bool
        elif item.type == 'selector':
            valid = type(value) is int and 0 <= value < len(item.items)
        else:
            valid = item.type in ('input', 'edit_text') and isinstance(value, str) and \
                len(value) <= min(4096, getattr(item, 'max_length', 4096))
        if not valid:
            raise ValueError('setting value')
        _instance.set_setting(item.key, value)
        if item.on_change:
            item.on_change(value)
    return _rows(path)


def _hook(req):
    op, account = req['op'], req['account']
    name = 'send_message_hook' if op == 'send' else req['name']
    matches = [priority for key, (part, priority) in _instance._hooks.items()
               if (key in name if part else key == name)]
    if not matches:
        return {'strategy': 'DEFAULT'}
    payload = SimpleNamespace(**req.get('data', {}))
    with account_scope(account):
        if op == 'send':
            payload.message, payload.peer = req['text'], req['peer']
            result = _instance.on_send_message_hook(account, payload)
        elif op == 'pre':
            result = _instance.pre_request_hook(name, account, payload)
        elif op == 'post':
            err = SimpleNamespace(**req['error']) if req.get('error') else None
            result = _instance.post_request_hook(name, account, payload if err is None else None, err)
        elif op == 'update':
            result = _instance.on_update_hook(name, account, payload)
        else:
            result = _instance.on_updates_hook(name, account, payload)
    if result is None:
        return {'strategy': 'DEFAULT'}
    if not isinstance(result, HookResult):
        raise TypeError('HookResult')
    reply = {'strategy': result.strategy.value}
    if result.strategy in (HookStrategy.MODIFY, HookStrategy.MODIFY_FINAL):
        key = dict(send='params', pre='request', post='response', update='update', updates='updates')[op]
        value = getattr(result, key)
        if value is None:
            value = payload
        values = value if isinstance(value, dict) else vars(value)
        if op == 'send':
            text = values['message']
            if not isinstance(text, str) or not 0 < len(text) <= 4096:
                raise ValueError('message length')
            reply['text'] = text
        else:
            reply['data'] = values
    return reply


def _run(req, source):
    op = req['op']
    reply = {}
    if op in ('inspect', 'load'):
        if not source or len(source) > 2 * 1024 * 1024:
            raise ValueError('source length')
        source = source.decode('utf-8-sig')
        if op == 'inspect':
            return {'metadata': get_metadata(source)}
        _load(req, source)
    elif _instance is None:
        raise RuntimeError('inactive')
    else:
        _current.update(account=req['account'], event=op, peer=req.get('peer', 0), schedule=[])
        if op == 'unload':
            _unload()
        elif op == 'event':
            _instance.on_app_event(AppEvent(req['event']))
        elif op in ('send', 'pre', 'post', 'update', 'updates'):
            reply = _hook(req)
        elif op in ('settings', 'change', 'click'):
            reply = _settings(req)
        elif op == 'menu':
            item = _instance._menus[req['item']]
            fn = item.on_long_click if req.get('long') else item.on_click
            context = req.get('context') or {}
            for name in ('user', 'chat', 'message'):
                if name in context:
                    context[name] = SimpleNamespace(**context[name])
            fn(context)
        elif op == 'timer':
            _current['callbacks'].pop(req['key'])()
        else:
            raise ValueError('unknown event')
    if _instance is not None and (_current.pop('routes_dirty', False) or op == 'load'):
        reply['hooks'] = _instance._hooks
        reply['menus'] = [{'id': key, 'type': m.menu_type.value, 'text': m.text, 'icon': m.icon,
                           'subtext': m.subtext, 'priority': m.priority, 'condition': m.condition,
                           'long': callable(m.on_long_click)} for key, m in _instance._menus.items()]
    if _instance is not None:
        for key in ('copy', 'draft', 'notice', 'notice_kind', 'reload', 'schedule'):
            if _current.get(key):
                reply[key] = _current[key]
            _current.pop(key, None)
    if _current.pop('dirty', False):
        reply['settings'] = _current['settings']
    return reply


def dispatch(request, source):
    try:
        if len(request) > 131072:
            raise ValueError('request')
        reply = _run(json.loads(request), source)
        reply['ok'] = True
        data = json.dumps(reply, ensure_ascii=False, allow_nan=False, separators=(',', ':')).encode()
        if len(data) > 131072:
            raise ValueError('response')
        return data
    except BaseException as exc:
        # Never send a traceback, absolute path, chat text or arbitrary exception message to Android.
        return json.dumps({'ok': False, 'error': type(exc).__name__[:60]}).encode()
    finally:
        _current.pop('log', None)
