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


class OnClickListener:
    """Pure-Python ExteraGram-compatible click listener wrapper."""

    def __init__(self, func):
        if not callable(func):
            raise TypeError('func must be callable')
        self._func = func

    def onClick(self, view=None):
        return self._func(view)

    def __call__(self, view=None):
        return self._func(view)


class OnLongClickListener:
    """Pure-Python ExteraGram-compatible long-click listener wrapper."""

    def __init__(self, func):
        if not callable(func):
            raise TypeError('func must be callable')
        self._func = func

    def onLongClick(self, view=None):
        return bool(self._func(view))

    def __call__(self, view=None):
        return bool(self._func(view))

