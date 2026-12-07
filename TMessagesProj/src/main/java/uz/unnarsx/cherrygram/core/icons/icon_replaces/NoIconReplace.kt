/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core.icons.icon_replaces

import uz.unnarsx.cherrygram.core.icons.newHashMap

class NoIconReplace : BaseIconReplace() {
    override val replaces: HashMap<Int, Int> = newHashMap()
}