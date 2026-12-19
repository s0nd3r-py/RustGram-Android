package uz.unnarsx.cherrygram.preferences;

import java.util.List;
import java.util.function.Predicate;

/** Pager positions run left to right even when the localized icon order runs right to left. */
final class IconPickerSelection<T extends Enum<T>> {
    private final List<T> icons;
    private final boolean rtl;
    private int index;
    private T active;
    private boolean scrolling;

    IconPickerSelection(List<T> icons, boolean rtl, T active, T preview) {
        this.icons = icons;
        this.rtl = rtl;
        this.active = active;
        index = icons.indexOf(preview);
        if (index < 0) index = Math.max(0, icons.indexOf(active));
    }

    int index() {
        return index;
    }

    int pageFor(int index) {
        return rtl ? icons.size() - 1 - index : index;
    }

    T iconAtPage(int page) {
        return icons.get(pageFor(page));
    }

    T preview() {
        return icons.get(index);
    }

    T active() {
        return active;
    }

    void setPage(int page) {
        index = pageFor(page);
    }

    void setScrolling(boolean scrolling) {
        this.scrolling = scrolling;
    }

    boolean canApply() {
        return !scrolling && preview() != active;
    }

    boolean apply(Predicate<T> save) {
        if (!canApply() || !save.test(preview())) return false;
        active = preview();
        return true;
    }
}
