/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.chats.gemini

import com.google.gson.annotations.SerializedName

class GeminiErrorDTO {

    data class ErrorResponse(
        val error: ErrorDetails
    )

    data class ErrorDetails(
        val code: Int,
        val message: String,
        val status: String,
        val details: List<ErrorDetail>? = null
    )

    data class ErrorDetail(
        @SerializedName("@type") val type: String,
        val reason: String? = null,
        val domain: String? = null,
        val metadata: Metadata? = null,
        val locale: String? = null,
        val localizedMessage: String? = null
    )

    data class Metadata(
        val service: String
    )

}