from plugin_settings import _current


class BulletinHelper:
    @classmethod
    def _emit(cls, message, kind='info'):
        _current['notice'] = str(message)[:220]
        _current['notice_kind'] = kind

    @classmethod
    def show_info(cls, message, fragment=None):
        cls._emit(message, 'info')

    @classmethod
    def show_error(cls, message, fragment=None):
        cls._emit(message, 'error')

    @classmethod
    def show_success(cls, message, fragment=None):
        cls._emit(message, 'success')

    @classmethod
    def show_simple(cls, text, icon_res_id, fragment=None):
        cls._emit(text, 'info')

    @classmethod
    def show_two_line(cls, title, subtitle, icon_res_id, fragment=None):
        cls._emit(f'{title}\n{subtitle}', 'two_line')
