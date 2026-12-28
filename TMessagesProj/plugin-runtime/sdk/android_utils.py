"""UI requests are data. Python callbacks never run in the Android UI process."""
from plugin_settings import _current


def run_on_ui_thread(func, delay=0):
    if delay:
        from client_utils import run_on_queue
        return run_on_queue(func, delay=delay)
    return func()


def log(data):
    # Kept only in the interpreter for the duration of this event. No chat text goes to logcat.
    _current['log'] = str(data)[:512]


def copy_to_clipboard(text):
    if _current['event'] not in {'click', 'menu'}:
        raise PermissionError('user action required')
    _current['copy'] = str(text)[:4096]


def R(fn):
    return fn
