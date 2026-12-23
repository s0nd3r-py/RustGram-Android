/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core;

import static org.telegram.messenger.LocaleController.getString;

import android.app.Activity;
import android.hardware.biometrics.BiometricManager;
import android.hardware.fingerprint.FingerprintManager;
import android.os.Build;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FingerprintController;
import org.telegram.messenger.R;
import org.telegram.messenger.support.fingerprint.FingerprintManagerCompat;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

import uz.unnarsx.cherrygram.core.configs.CherrygramDebugConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig;

public class CGBiometricPrompt {

    private static BiometricPrompt.PromptInfo createPromptInfo() {
        BiometricPrompt.PromptInfo.Builder builder = new BiometricPrompt.PromptInfo.Builder();
        builder.setTitle(getString(R.string.CG_AppName));
        if (!CherrygramPrivacyConfig.INSTANCE.getAllowSystemPasscode()) {
            builder.setNegativeButtonText(getString(R.string.Cancel));
        }
//        builder.setAllowedAuthenticators(BIOMETRIC_STRONG | DEVICE_CREDENTIAL);
        builder.setDeviceCredentialAllowed(CherrygramPrivacyConfig.INSTANCE.getAllowSystemPasscode());
        builder.setConfirmationRequired(false);

        return builder.build();
    }

    private static BiometricPrompt.AuthenticationCallback createCallback(
            Consumer<BiometricPrompt.AuthenticationResult> onSuccess,
            Runnable onFailed,
            BiConsumer<Integer, CharSequence> onError
    ) {
        return new BiometricPrompt.AuthenticationCallback() {
            @Override
            public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                if (onSuccess != null) onSuccess.accept(result);
            }

            @Override
            public void onAuthenticationFailed() {
                if (onFailed != null) onFailed.run();
            }

            @Override
            public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                if (onError != null) onError.accept(errorCode, errString);
            }
        };
    }

    public static void callBiometricPrompt(Activity activity, CGBiometricListener listener) {
        BiometricPrompt prompt = new BiometricPrompt(
                (FragmentActivity) activity,
                ContextCompat.getMainExecutor(activity),
                createCallback(
                        listener::onSuccess,
                        listener::onFailed,
                        listener::onError
                )
        );
        prompt.authenticate(createPromptInfo());
    }

    public static void prompt(Activity activity, Runnable successCallback) {
        prompt(activity, successCallback, null);
    }

    public static void prompt(Activity activity, Runnable successCallback, Runnable failCallback) {
        CGBiometricPrompt.callBiometricPrompt(activity, new CGBiometricPrompt.CGBiometricListener() {
            @Override
            public void onSuccess(BiometricPrompt.AuthenticationResult result) {
                if (successCallback != null) successCallback.run();
                if (CherrygramDebugConfig.INSTANCE.getShowRPCErrors())
                    Toast.makeText(activity, "Success", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onFailed() {
                if (failCallback != null) failCallback.run();
                if (CherrygramDebugConfig.INSTANCE.getShowRPCErrors())
                    Toast.makeText(activity, "Fail", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onError(int error, CharSequence msg) {
                if (failCallback != null) failCallback.run();
                if (CherrygramDebugConfig.INSTANCE.getShowRPCErrors())
                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    public interface CGBiometricListener {
        void onSuccess(BiometricPrompt.AuthenticationResult result);
        void onFailed();
        void onError(int error, CharSequence msg);
    }

    public static boolean hasBiometricEnrolled() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            BiometricManager biometricManager = ApplicationLoader.applicationContext.getSystemService(BiometricManager.class);
            if (biometricManager == null) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS;
            } else {
                return biometricManager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS;
            }
        } else {
            return hasEnrolledFingerprints();
        }
    }

    public static boolean hasEnrolledFingerprints() {
        FingerprintManager fingerprintManager = ApplicationLoader.applicationContext.getSystemService(FingerprintManager.class);
        if (fingerprintManager != null) {
            try {
                return fingerprintManager.isHardwareDetected() && fingerprintManager.hasEnrolledFingerprints();
            } catch (SecurityException e) {
                CherrygramLogger.e(e);
                return false;
            }
        } else {
            try {
                FingerprintManagerCompat compat = FingerprintManagerCompat.from(ApplicationLoader.applicationContext);
                return compat.isHardwareDetected() && compat.hasEnrolledFingerprints();
            } catch (Throwable e) {
                CherrygramLogger.e(e);
                return false;
            }
        }
    }

    public static int getBiometricIconResId() {
        boolean hasFingerprint = hasEnrolledFingerprints();
        boolean hasFace = false;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            BiometricManager bm = ApplicationLoader.applicationContext.getSystemService(BiometricManager.class);
            if (bm != null && bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS && !hasFingerprint) {
                hasFace = true;
            } else if (bm != null && bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS && hasFingerprint) {
                hasFace = true;
            }
        }

        if (hasFingerprint && hasFace) return R.drawable.fingerprint;
        if (hasFingerprint) return R.drawable.fingerprint;
        if (hasFace) return R.drawable.face_scan_square_filled_solar;
        return R.drawable.fingerprint;
    }

    private static final String TAG = "CGBiometricPrompt";

    /** One settings check. Release the fragment even if AndroidX retains its callback. */
    public static final class SettingsPrompt extends BiometricPrompt.AuthenticationCallback {
        private final BiometricPrompt prompt;
        private CGBiometricListener listener;

        private boolean testKey;

        public SettingsPrompt(FragmentActivity activity, CGBiometricListener listener) {
            this.listener = listener;
            prompt = new BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), this);
        }

        public void start(boolean testKey) {
            this.testKey = testKey;
            if (testKey) {
                FingerprintController.checkKeyReady();
                FingerprintController.deleteInvalidKey();
                FingerprintController.checkKeyReady();
            }
            prompt.authenticate(createPromptInfo());
        }

        public void cancel() {
            listener = null;
            prompt.cancelAuthentication();
        }

        @Override
        public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
            CGBiometricListener callback = listener;
            listener = null;
            if (callback == null) return;
            if (testKey && FingerprintController.isKeyReady() && FingerprintController.checkDeviceFingerprintsChanged()) {
                FingerprintController.deleteInvalidKey();
            }
            callback.onSuccess(result);
        }

        @Override
        public void onAuthenticationFailed() {
            if (listener != null) listener.onFailed();
        }

        @Override
        public void onAuthenticationError(int errorCode, @NonNull CharSequence message) {
            CGBiometricListener callback = listener;
            listener = null;
            if (callback != null) callback.onError(errorCode, message);
        }
    }

    private static boolean isFirstCheck = true;
    private static boolean fingerprintCachedState = false;

    public static boolean hasFingerprintCached() {
        if (isFirstCheck) {
            reloadFingerprintState();
        }

        return fingerprintCachedState;
    }

    public static void reloadFingerprintState() {
        isFirstCheck = false;
        fingerprintCachedState = hasFingerprintInternal();
    }

    private static boolean hasFingerprintInternal() {
        try {
            CherrygramLogger.d(TAG, () -> "Starting fingerprint check...");

            FingerprintManagerCompat fingerprintManager = FingerprintManagerCompat.from(ApplicationLoader.applicationContext);

            boolean conditions = fingerprintManager.isHardwareDetected();
            boolean finalConditions = conditions;
            CherrygramLogger.d(TAG, () -> "Fingerprint hardware detected: " + finalConditions);

            conditions &= fingerprintManager.hasEnrolledFingerprints();
            CherrygramLogger.d(TAG, () -> "Enrolled fingerprints: " + fingerprintManager.hasEnrolledFingerprints());

            conditions &= FingerprintController.isKeyReady();
            CherrygramLogger.d(TAG, () -> "Fingerprint key ready: " + FingerprintController.isKeyReady());

            conditions &= !FingerprintController.checkDeviceFingerprintsChanged();
            CherrygramLogger.d(TAG, () -> "Device fingerprints changed: " + !FingerprintController.checkDeviceFingerprintsChanged());

            CherrygramLogger.d(TAG, () -> "Final fingerprint check result: " + finalConditions);
            return conditions;
        } catch (Throwable e) {
            CherrygramLogger.e(TAG, () -> "Error checking fingerprint availability", e);
        }
        return false;
    }

}
