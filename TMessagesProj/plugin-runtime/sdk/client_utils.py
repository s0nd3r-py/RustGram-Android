from contextlib import contextmanager
from plugin_settings import _current

PLUGINS_QUEUE = 'pluginsQueue'
GLOBAL_QUEUE = 'globalQueue'
STAGE_QUEUE = 'stageQueue'
CACHE_CLEAR_QUEUE = 'cacheClearQueue'
SEARCH_QUEUE = 'searchQueue'
PHONE_BOOK_QUEUE = 'phoneBookQueue'
THEME_QUEUE = 'themeQueue'
EXTERNAL_NETWORK_QUEUE = 'externalNetworkQueue'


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


def _extract_formatted_text(text: str, parse_mode):
    if not parse_mode:
        return text
    mode = str(parse_mode).strip().lower()
    if mode in ('html', 'htm'):
        from extera_utils.text_formatting import parse_text
        parsed = parse_text(text)
        return parsed.get('message', text) if isinstance(parsed, dict) else text
    if mode in ('markdown', 'md', 'markdownv2'):
        from markdown_utils import parse_markdown
        parsed = parse_markdown(text)
        return getattr(parsed, 'text', text)
    raise ValueError('unsupported parse_mode')


def _require_current_chat_draft(peer, account):
    if _current['event'] not in {'menu', 'send'}:
        raise PermissionError('current chat only')
    if account is not None and account != _current['account']:
        raise PermissionError('other account')
    if peer != _current['peer'] or not _current['peer']:
        raise PermissionError('other chat')


def send_message(params: dict, parse_mode=None, *, account=None):
    """Return a proposed reply for the current chat. The user reviews it in the editor."""
    if not isinstance(params, dict):
        raise TypeError('params must be dict')
    _require_current_chat_draft(params.get('peer', _current['peer']), account)
    text = _extract_formatted_text(str(params['message']), parse_mode)
    _current['draft'] = text[:4096]


def send_text(peer, text: str, reply_to_msg_id=None, parse_mode=None, *, account=None):
    """ExteraGram SDK convenience wrapper routing into the isolated draft editor."""
    params = {'peer': peer, 'message': str(text)}
    if reply_to_msg_id is not None:
        params['replyToMsg'] = reply_to_msg_id
    send_message(params, parse_mode=parse_mode, account=account)


def send_photo(peer, path: str, caption: str = '', *, account=None, **_kwargs):
    _require_current_chat_draft(peer, account)
    raise PermissionError('media upload unavailable in isolated runtime')


def send_document(peer, path: str, caption: str = '', *, account=None, **_kwargs):
    _require_current_chat_draft(peer, account)
    raise PermissionError('media upload unavailable in isolated runtime')


def send_video(peer, path: str, caption: str = '', *, account=None, **_kwargs):
    _require_current_chat_draft(peer, account)
    raise PermissionError('media upload unavailable in isolated runtime')


def send_audio(peer, path: str, caption: str = '', *, account=None, **_kwargs):
    _require_current_chat_draft(peer, account)
    raise PermissionError('media upload unavailable in isolated runtime')


class IsolatedClient:
    """Scoped ExteraGram-style client handle bound to an account inside the isolated runtime."""

    def __init__(self, account=None):
        self.account = _current['account'] if account is None else int(account)

    def get_selected_account(self):
        return _current['account']

    def send_message(self, params: dict, parse_mode=None):
        return send_message(params, parse_mode=parse_mode, account=self.account)

    def send_text(self, peer, text: str, reply_to_msg_id=None, parse_mode=None):
        return send_text(peer, text, reply_to_msg_id=reply_to_msg_id, parse_mode=parse_mode, account=self.account)

    def send_photo(self, peer, path: str, caption: str = '', **kwargs):
        return send_photo(peer, path, caption=caption, account=self.account, **kwargs)

    def send_document(self, peer, path: str, caption: str = '', **kwargs):
        return send_document(peer, path, caption=caption, account=self.account, **kwargs)

    def send_video(self, peer, path: str, caption: str = '', **kwargs):
        return send_video(peer, path, caption=caption, account=self.account, **kwargs)

    def send_audio(self, peer, path: str, caption: str = '', **kwargs):
        return send_audio(peer, path, caption=caption, account=self.account, **kwargs)


def get_client(account=None):
    return IsolatedClient(account)

