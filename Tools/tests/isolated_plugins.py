"""Exercise the same byte protocol used by the isolated CPython service, without Android or Gradle."""
import json
from pathlib import Path
import sys
import unittest

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'TMessagesProj/plugin-runtime/sdk'))
from rustgram_dispatch import dispatch

FIXTURE = '''
__id__ = "Test_Plugin-01"
__name__ = "Проверка"
__author__ = "Sample"
__min_version__ = "11.0.0"
__version__ = 1.0
from base_plugin import *
from ui.settings import Switch, Input, Text, Selector, EditText, Header, Divider
from ui.bulletin import BulletinHelper
from android_utils import copy_to_clipboard
from client_utils import get_hook_account, run_on_queue, send_message

class Example(BasePlugin):
    def on_plugin_load(self):
        self.add_on_send_message_hook(priority=40)
        self.add_hook('messages_', True)
        self.add_hook('TL_update', True)
        self.add_menu_item(MenuItemData(MenuItemType.MAIN_MENU, 'Demo', self.menu))
        self.register_cleanup(lambda: self.set_setting('closed', True))
        handle = self.register_cleanup(lambda: self.set_setting('once', self.get_setting('once', 0) + 1))
        assert not handle.cancelled
        handle.cancel()
        handle.cancel()
        assert handle.cancelled
        self.register_cleanup(lambda: (_ for _ in ()).throw(RuntimeError('cleanup fixture')))
        run_on_queue(lambda: BulletinHelper.show_info('ok'), delay=100)

    def on_app_event(self, event_type):
        self.set_setting('event', event_type.value)

    def menu(self, ctx):
        assert ctx['user'].id == ctx['dialog_id'] and ctx['message'].id == 42
        send_message(dict(peer=ctx['dialog_id'], message='Привет'))

    def create_settings(self):
        return [Header('Settings'), Switch('enabled', 'On', True, on_change=self.changed),
                Selector('theme', 'Tone', 1, ['Dark', 'Light'], dialog=True), Input('word', 'Word'),
                Text('Copy', on_click=lambda _: copy_to_clipboard('copy me')),
                Text('Page', create_sub_fragment=lambda: [EditText('extra', 'More')]), Divider()]

    def changed(self, value):
        self.set_setting('called', value, True)

    def on_send_message_hook(self, account, params):
        assert get_hook_account() == account == 2
        if params.message == 'stop':
            return HookResult(strategy=HookStrategy.CANCEL)
        if params.message == 'fail':
            raise SystemExit('private text')
        if params.message == 'large':
            return HookResult(HookStrategy.MODIFY, params=dict(message='x' * 4097))
        if not self.get_setting('enabled', True):
            return None
        params.message = '✅ ' + params.message
        return HookResult(strategy=HookStrategy.MODIFY_FINAL, params=params)

    def pre_request_hook(self, name, account, request):
        request.message = request.message.upper()
        return HookResult(strategy=HookStrategy.MODIFY, request=request)

    def post_request_hook(self, name, account, response, error):
        assert get_hook_account() == account == 2
        self.set_setting('post', error.code if error else response.type)

    def on_update_hook(self, name, account, update):
        self.set_setting('update', update.type)

    def on_updates_hook(self, name, account, updates):
        self.set_setting('count', updates.count)
'''.encode()


def rpc(op, source=None, **kw):
    request = json.dumps(dict(op=op, account=2, **kw)).encode()
    return json.loads(dispatch(request, source))


class IsolationProtocol(unittest.TestCase):
    def test_formatting(self):
        from markdown_utils import parse_markdown
        from extera_utils.text_formatting import parse_text
        rich = parse_markdown('😀 *а _бв_ г*')
        self.assertEqual(rich.text, '😀 а бв г')
        self.assertEqual([(e.offset, e.length) for e in rich.entities], [(3, 6), (5, 2)])
        caption = parse_text('😀 <b>Да</b>', is_caption=True)
        self.assertEqual(caption['caption'], '😀 Да')
        self.assertEqual([(e.offset, e.length) for e in caption['entities']], [(3, 2)])
        self.assertEqual(type(caption['entities'][0]).__name__, 'TL_messageEntityBold')

    def test_failed_load(self):
        import rustgram_dispatch as runtime
        from plugin_settings import _current
        import log_utils
        key = 'Test_Plugin-01'
        failed = FIXTURE.replace(b'self.add_on_send_message_hook(priority=40)', b'self.log("start"); raise KeyError()')
        for source in (failed, FIXTURE + b'\nraise ImportError()\n'):
            self.assertFalse(rpc('load', source, id=key)['ok'])
            self.assertIsNone(runtime._instance)
            self.assertNotIn('_rg_plugin', sys.modules)
            self.assertNotIn(key, log_utils._plugin_loggers)
            self.assertFalse(_current['callbacks'])
        self.assertTrue(rpc('load', FIXTURE, id=key)['ok'])
        plugin = runtime._instance
        self.assertTrue(plugin.enabled)
        self.assertTrue(plugin.initialized)
        self.assertEqual(plugin.requirements, [])
        self.assertFalse(plugin.stop_event.is_set())
        records = []
        plugin.logger.add_handler(records.append)
        plugin.log('тест')
        self.assertEqual([r.message for r in records], ['тест'])
        self.assertTrue(rpc('unload')['ok'])
        self.assertNotIn(key, log_utils._plugin_loggers)
        self.assertFalse(plugin.enabled)
        self.assertFalse(plugin.initialized)
        self.assertTrue(plugin.stop_event.is_set())
        self.assertFalse(_current['callbacks'])


    def test_route_changes(self):
        import rustgram_dispatch as runtime
        source = FIXTURE + b'\n__requirements__ = ["sample>=1,<3", "second"]\n'
        requirements = ['sample>=1,<3', 'second']
        self.assertEqual(rpc('inspect', source)['metadata']['requirements'], requirements)
        self.assertFalse(rpc('inspect', FIXTURE + b'\n__requirements__ = [get_name()]\n')['ok'])
        self.assertTrue(rpc('load', source, id='Test_Plugin-01')['ok'])
        try:
            plugin = runtime._instance
            self.assertEqual(plugin.requirements, requirements)
            self.assertNotIn('menus', rpc('event', event='app_pause'))
            plugin.remove_menu_item('0')
            plugin.remove_hook('messages_')
            updated = rpc('event', event='app_resume')
            self.assertEqual(updated['menus'], [])
            self.assertNotIn('messages_', updated['hooks'])
            self.assertNotIn('hooks', rpc('event', event='app_pause'))
            plugin.clear_hooks()
            self.assertEqual(rpc('event', event='app_resume')['hooks'], {})
        finally:
            self.assertTrue(rpc('unload')['ok'])

    def test_inspect(self):
        for source in (FIXTURE, b'\xef\xbb\xbf' + FIXTURE + b'\nraise RuntimeError("never execute")\n'):
            meta = rpc('inspect', source)['metadata']
            self.assertEqual(meta['id'], 'Test_Plugin-01')
            self.assertEqual(meta['name'], 'Проверка')
            self.assertEqual(meta['app_version'], '>=11.0.0')
        self.assertEqual(rpc('inspect', FIXTURE + b'import java\n')['metadata']['unsupported'], ['java'])
        for bad in (b'', b'\xff', b'x' * 2097153, FIXTURE + b'break', FIXTURE + b'__id__="swap"',
                    FIXTURE.replace(b'Test_Plugin-01', b'../x'), FIXTURE.replace(b'1.0', b'exec(1)')):
            self.assertFalse(rpc('inspect', bad)['ok'])
        self.assertFalse(rpc('load', FIXTURE, id='changed')['ok'])
        self.assertFalse(json.loads(dispatch(b' ' * 131073, None))['ok'])

    def test_runtime(self):
        first = rpc('load', FIXTURE, id='Test_Plugin-01')
        self.assertEqual(first['hooks']['send_message_hook'], [False, 40])
        self.assertEqual(first['menus'][0]['text'], 'Demo')
        self.assertEqual(first['schedule'], [[1, 100]])
        self.assertEqual(rpc('timer', key=1)['notice'], 'ok')
        self.assertEqual(rpc('event', event='app_pause')['settings']['event'], 'app_pause')
        context = {'dialog_id': 5, 'user': {'id': 5}, 'message': {'id': 42}}
        self.assertEqual(rpc('menu', item='0', peer=5, context=context)['draft'], 'Привет')
        self.assertFalse(rpc('menu', item='0', peer=3, context=context)['ok'])
        self.assertEqual(rpc('send', peer=1, text='stop')['strategy'], 'CANCEL')
        self.assertEqual(rpc('send', peer=1, text='fail'), {'ok': False, 'error': 'SystemExit'})
        self.assertFalse(rpc('send', peer=1, text='large')['ok'])
        self.assertEqual(rpc('send', peer=1, text='🦀')['text'], '✅ 🦀')
        self.assertEqual(rpc('pre', name='messages_sendMessage', data={'message': 'test'})['data']['message'], 'TEST')
        self.assertEqual(rpc('pre', name='auth_signIn')['strategy'], 'DEFAULT')
        name = 'TL_messages_getHistory'
        self.assertEqual(rpc('post', name=name, data={'type': name})['settings']['post'], name)
        self.assertEqual(rpc('post', name=name, error={'code': 429})['settings']['post'], 429)
        self.assertEqual(rpc('update', name='TL_updateNewMessage', data={'type': 'new'})['settings']['update'], 'new')
        self.assertEqual(rpc('updates', name='TL_updates', data={'count': 8})['settings']['count'], 8)
        page = rpc('settings')
        self.assertEqual(len(page['rows']), 7)
        self.assertTrue(page['rows'][2]['dialog'])
        rev = page['revision']
        self.assertFalse(rpc('change', index=2, revision=rev, value=-1)['ok'])
        self.assertFalse(rpc('change', index=1, revision=rev, value=0)['ok'])
        page = rpc('change', index=1, revision=rev, value=False)
        self.assertFalse(page['settings']['called'])
        self.assertTrue(page['reload'])
        self.assertEqual(rpc('send', peer=1, text='plain')['strategy'], 'DEFAULT')
        self.assertEqual(rpc('click', index=4, revision=page['revision'])['copy'], 'copy me')
        self.assertNotIn('copy', rpc('click', index=4, revision=rev))
        sub = rpc('settings', path=[5])
        self.assertEqual(sub['rows'][0]['type'], 'edit_text')
        self.assertEqual(rpc('change', path=[5], index=0, revision=sub['revision'], value='Я')['settings']['extra'], 'Я')
        saved = rpc('unload')['settings']
        self.assertTrue(saved['closed'])
        self.assertEqual(saved['once'], 1)
        self.assertFalse(rpc('settings')['ok'])
        self.assertTrue(rpc('load', FIXTURE, id='Test_Plugin-01', settings=saved)['ok'])
        self.assertFalse(rpc('settings')['rows'][1]['value'])
        self.assertTrue(rpc('unload')['ok'])

    def test_exteragram_sdk_compat(self):
        import client_utils
        from android_utils import OnClickListener, OnLongClickListener
        for q in (client_utils.CACHE_CLEAR_QUEUE, client_utils.SEARCH_QUEUE,
                  client_utils.PHONE_BOOK_QUEUE, client_utils.THEME_QUEUE,
                  client_utils.EXTERNAL_NETWORK_QUEUE):
            self.assertTrue(isinstance(q, str) and q)
        clicked = []
        OnClickListener(lambda v: clicked.append(v)).onClick('btn')
        self.assertEqual(clicked, ['btn'])
        self.assertTrue(OnLongClickListener(lambda v: 1).onLongClick('row'))

        src = '''
__id__ = "ExteraCompat01"
__name__ = "Extera Compat"
__author__ = "Tester"
__version__ = "1.2.0"
__sdk_version__ = "1.4.4"
__category__ = ["chats", "tools"]
from base_plugin import *
from client_utils import send_text, send_photo

class CompatPlugin(BasePlugin):
    def on_plugin_load(self):
        assert self.get_id() == "ExteraCompat01"
        assert self.get_name() == "Extera Compat"
        assert self.get_version() == "1.2.0"
        assert self.get_author() == "Tester"
        assert self.get_category() == "chats,tools"
        self.add_hook("TL_messages_setTyping")
        self.add_hook("TL_updateUserStatus")
        self.add_menu_item(MenuItemData(MenuItemType.MESSAGE_CONTEXT_MENU, "HTML", self.menu_html))
        self.add_menu_item(MenuItemData(MenuItemType.MESSAGE_CONTEXT_MENU, "MD", self.menu_md))
        self.add_menu_item(MenuItemData(MenuItemType.MESSAGE_CONTEXT_MENU, "Photo", self.menu_photo))

    def menu_html(self, ctx):
        self.client().send_text(ctx["dialog_id"], "<b>Hello</b> world", parse_mode="HTML")

    def menu_md(self, ctx):
        send_text(ctx["dialog_id"], "*Hi* _there_", parse_mode="Markdown")

    def menu_photo(self, ctx):
        send_photo(ctx["dialog_id"], "/tmp/a.jpg")

    def pre_request_hook(self, name, account, request):
        if name == "TL_messages_setTyping":
            return HookResult(strategy=HookStrategy.CANCEL)
        return HookResult()

    def on_update_hook(self, name, account, update):
        self.set_setting("last_update", update.type)
'''.encode()
        meta = rpc('inspect', src)['metadata']
        self.assertEqual(meta['category'], 'chats,tools')
        self.assertEqual(meta['sdk_version'], '1.4.4')
        self.assertIn('draft', meta['capabilities'])
        bad_cat = src.replace(b'["chats", "tools"]', b'["a", "b", "c", "d"]')
        self.assertFalse(rpc('inspect', bad_cat)['ok'])

        loaded = rpc('load', src, id='ExteraCompat01')
        self.assertTrue(loaded['ok'])
        ctx = {'dialog_id': 77, 'user': {'id': 77}}
        self.assertEqual(rpc('menu', item='0', peer=77, context=ctx)['draft'], 'Hello world')
        self.assertEqual(rpc('menu', item='1', peer=77, context=ctx)['draft'], 'Hi there')
        self.assertFalse(rpc('menu', item='2', peer=77, context=ctx)['ok'])
        self.assertEqual(rpc('pre', name='TL_messages_setTyping', data={'type': 'typing'})['strategy'], 'CANCEL')
        self.assertEqual(
            rpc('update', name='TL_updateUserStatus', data={'type': 'online'})['settings']['last_update'],
            'online',
        )
        self.assertTrue(rpc('unload')['ok'])


if __name__ == '__main__':
    unittest.main()
