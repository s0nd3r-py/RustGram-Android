from plugin_settings import _current


class BulletinHelper:
    @classmethod
    def show_info(cls, message, fragment=None):
        _current['notice'] = str(message)[:220]

    show_error = show_success = show_info

    @classmethod
    def show_simple(cls, text, icon_res_id, fragment=None):
        cls.show_info(text)

    @classmethod
    def show_two_line(cls, title, subtitle, icon_res_id, fragment=None):
        cls.show_info(f'{title}\n{subtitle}')
