"""State for one isolated plugin. The Android broker commits updates to its private store."""
import copy

_current = {'meta': {}, 'settings': {}, 'account': 0}


def _check(plugin_id):
    if plugin_id != _current['meta'].get('id'):
        raise PermissionError('different plugin')


def get_setting(plugin_id, key, default=None):
    _check(plugin_id)
    return copy.deepcopy(_current['settings'].get(key, default))


def set_setting(plugin_id, key, value, reload_settings=False):
    _check(plugin_id)
    if not isinstance(key, str) or not 1 <= len(key) <= 128:
        raise ValueError('setting key')
    _current['settings'][key] = copy.deepcopy(value)
    _current['dirty'] = True
    _current['reload'] = _current.get('reload', False) or reload_settings


def clear_settings(plugin_id):
    set_all_settings(plugin_id, {}, True)


def get_all_settings(plugin_id):
    _check(plugin_id)
    return copy.deepcopy(_current['settings'])


def set_all_settings(plugin_id, settings, reload_settings=True):
    _check(plugin_id)
    if not isinstance(settings, dict) or len(settings) > 256:
        raise ValueError('settings')
    _current['settings'] = copy.deepcopy(settings)
    _current.update(dirty=True, reload=reload_settings)
