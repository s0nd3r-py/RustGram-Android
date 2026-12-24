package me.s0nd3r.rustgram.design

/**
 * Native host metrics from compose-miuix-ui/miuix at 25f832fc.
 *
 * basic/Card.kt: 16 dp corners; basic/Component.kt: 16 dp inside margin;
 * example/component/GroupedCard.kt: 12 dp outer gutter; basic/NavigationBar.kt:
 * 56 dp item, 26 dp icon, 8 dp icon inset, 12 sp label. The Telegram host owns
 * system insets and gestures; the remaining 8 dp in its 64 dp bar is bottom space.
 * Controls, type styles, shapes and motion come from the real Miuix dependency.
 */
object MiuixTokens {
    const val CARD = 16
    const val CARD_LARGE = 20
    const val GUTTER = 12
    const val ROW_INSET = 16
    const val TOP_APP_BAR = 56
    const val NAVIGATION_ITEM = 56
    const val NAVIGATION_ICON = 26
    const val NAVIGATION_ICON_TOP = 8
    const val NAVIGATION_LABEL = 12
    const val NAVIGATION_HOST = 64
    const val TOUCH = 48

    const val SELECTED_PRESSED_ALPHA = .5f
    const val UNSELECTED_PRESSED_ALPHA = .6f
    const val UNSELECTED_ALPHA = .4f
}
