"""Value objects for text formatters. No access to host objects or the Java runtime."""


class MessageEntity:
    offset = length = document_id = 0
    collapsed = False
    language = url = None


class TLRPC:
    MessageEntity = MessageEntity

    class TL_messageEntityBlockquote(MessageEntity):
        pass

    class TL_messageEntityBold(MessageEntity):
        pass

    class TL_messageEntityCode(MessageEntity):
        pass

    class TL_messageEntityCustomEmoji(MessageEntity):
        pass

    class TL_messageEntityItalic(MessageEntity):
        pass

    class TL_messageEntityPre(MessageEntity):
        pass

    class TL_messageEntitySpoiler(MessageEntity):
        pass

    class TL_messageEntityStrike(MessageEntity):
        pass

    class TL_messageEntityTextUrl(MessageEntity):
        pass

    class TL_messageEntityUnderline(MessageEntity):
        pass
