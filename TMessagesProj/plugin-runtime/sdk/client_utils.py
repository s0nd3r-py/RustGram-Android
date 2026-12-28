from contextlib import contextmanager
from plugin_settings import _current

PLUGINS_QUEUE = 'pluginsQueue'
GLOBAL_QUEUE = 'globalQueue'
STAGE_QUEUE = 'stageQueue'


def get_selected_account():
    return _current['account']


def get_hook_account():
    return _current.get('hook_account')


@contextmanager
def account_scope(account):
    prev = _current.get('hook_account')
    try:
        _current['hook_account'] = account
        yield
    finally:
        _current['hook_account'] = prev


def run_on_queue(fn, queue_name=PLUGINS_QUEUE, delay=0):
    # Delayed calls are scheduled in the host, with no long-running interpreter loop.
    if not delay:
        return fn()
    callbacks = _current['callbacks']
    if len(callbacks) >= 16:
        raise ValueError('callback limit')
    key = _current['sequence'] = _current['sequence'] + 1
    callbacks[key] = fn
    _current['schedule'].append([key, min(60000, max(1, int(delay)))])


def send_message(params: dict, parse_mode=None, *, account=None):
    """Return a proposed reply for the current chat. The user reviews it in the editor."""
    if not isinstance(params, dict) or _current['event'] not in {'menu', 'send'}:
        raise PermissionError('current chat only')
    if account is not None and account != _current['account']:
        raise PermissionError('other account')
    if params.get('peer', _current['peer']) != _current['peer'] or not _current['peer']:
        raise PermissionError('other chat')
    _current['draft'] = str(params['message'])[:4096]
