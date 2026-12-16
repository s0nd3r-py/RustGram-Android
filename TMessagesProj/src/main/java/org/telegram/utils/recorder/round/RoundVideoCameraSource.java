/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 3 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package org.telegram.utils.recorder.round;

import androidx.annotation.NonNull;

abstract class RoundVideoCameraSource {

    abstract void startSegment(
            @NonNull RoundVideoMp4Writer writer,
            long timelineOffsetUs,
            @NonNull RoundVideoSession.CameraFacing facing
    );

    abstract boolean setCameraFacing(@NonNull RoundVideoSession.CameraFacing facing);

    abstract boolean setZoom(float progress);

    abstract boolean setTorchEnabled(boolean enabled);

    abstract boolean stopSegment();

    abstract void release();

}
