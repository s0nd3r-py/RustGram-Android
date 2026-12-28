package uz.unnarsx.cherrygram.preferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Run with the production IconPickerSelection on a host JDK. */
public class IconPickerSelectionTest {
    private enum Icon { DEFAULT, BLUE, NIGHT, UNAVAILABLE }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        for (boolean rtl : new boolean[]{false, true}) {
            List<Icon> icons = rtl ? Arrays.asList(Icon.NIGHT, Icon.BLUE, Icon.DEFAULT)
                    : Arrays.asList(Icon.DEFAULT, Icon.BLUE, Icon.NIGHT);
            List<Icon> saves = new ArrayList<>();
            IconPickerSelection<Icon> picker = new IconPickerSelection<>(icons, Icon.BLUE, null);
            check(picker.preview() == Icon.BLUE && !picker.apply(saves::add), "opens at the selected icon");
            picker.setScrolling(true);
            picker.select(Icon.NIGHT);
            check(picker.preview() == Icon.NIGHT && !picker.apply(saves::add), "settling must block apply");
            picker.select(Icon.BLUE);
            picker.setScrolling(false);
            check(!picker.canApply() && saves.isEmpty(), "cancelled drag must not switch icons");

            check(!picker.select(Icon.BLUE) && !picker.select(Icon.UNAVAILABLE), "ignored selections");
            check(picker.select(Icon.DEFAULT), "choose a visible icon");
            check(picker.preview() == Icon.DEFAULT && picker.active() == Icon.BLUE, "preview is temporary");
            check(!picker.apply(icon -> false) && picker.canApply(), "failed save is retryable");
            check(picker.active() == Icon.BLUE, "failed save keeps the current icon");
            check(picker.apply(saves::add) && !picker.apply(saves::add), "apply is idempotent");
            check(saves.equals(Arrays.asList(Icon.DEFAULT)), "only the preview should be saved once");

            picker = new IconPickerSelection<>(icons, Icon.DEFAULT, Icon.NIGHT);
            check(picker.preview() == Icon.NIGHT, "recreated preview");
            picker = new IconPickerSelection<>(icons, Icon.UNAVAILABLE, null);
            check(picker.preview() == icons.get(0) && picker.active() == Icon.UNAVAILABLE && picker.canApply(), "filtered icon must not silently switch");
        }
    }
}
