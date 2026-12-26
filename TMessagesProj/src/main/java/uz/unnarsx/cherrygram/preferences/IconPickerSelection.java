package uz.unnarsx.cherrygram.preferences;

import java.util.List;
import java.util.function.Predicate;

/** Selection follows the icon itself, independent of the layout direction and scroll offset. */
final class IconPickerSelection<T extends Enum<T>> {
    private final List<T> icons;
    private T active;
    private T preview;
    private boolean scrolling;

    IconPickerSelection(List<T> icons, T active, T preview) {
        if (icons.isEmpty()) throw new IllegalArgumentException("No launcher icons");
        this.icons = icons;
        this.active = active;
        this.preview = preview != null && icons.contains(preview) ? preview
                : active != null && icons.contains(active) ? active : icons.get(0);
    }

    T preview() {
        return preview;
    }

    T active() {
        return active;
    }

    boolean select(T icon) {
        if (icon == null || icon == preview || !icons.contains(icon)) return false;
        preview = icon;
        return true;
    }

    void setScrolling(boolean scrolling) {
        this.scrolling = scrolling;
    }

    boolean canApply() {
        return !scrolling && preview != active;
    }

    boolean apply(Predicate<T> save) {
        if (!canApply() || !save.test(preview)) return false;
        active = preview;
        return true;
    }
}
