package li.gkd.app.network

import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * GitHub App OAuth Device Flow.
 *
 * The Client ID is public and must be supplied by the app configuration.
 * Never put a client secret or a user's password in the Android application.
 */
class GithubAppDeviceFlow(
    private val clientId: String = GithubAppConfig.CLIENT_ID,
) {
    init {
        require(clientId.isNotBlank()) { "GitHub App Client ID is not configured" }
    }

    suspend fun requestDeviceCode(): GithubDeviceAuthorization {
        val response = NetworkClients.client.post("$GITHUB_LOGIN/device/code") {
            header(HttpHeaders.Accept, ContentType.Application.Json.toString())
            setBody(
                FormDataContent(
                    Parameters.build {
                        append("client_id", clientId)
                        // Requests expiring access + refresh tokens.
                        append("scope", "offline_access")
                    },
                ),
            )
        }
        val body = response.body<GithubDeviceCodeResponse>()
        if (body.deviceCode.isNullOrBlank() ||
            body.userCode.isNullOrBlank() ||
            body.verificationUri.isNullOrBlank() ||
            body.expiresIn == null ||
            body.interval == null
        ) {
            throw GithubDeviceFlowException(
                body.errorDescription ?: body.error ?: "GitHub returned an incomplete device code",
            )
        }
        return GithubDeviceAuthorization(
            deviceCode = body.deviceCode,
            userCode = body.userCode,
            verificationUri = body.verificationUri,
            expiresInSeconds = body.expiresIn,
            pollingIntervalSeconds = body.interval,
        )
    }

    /**
     * Polls only at GitHub's requested interval. Cancellation is propagated so the UI
     * can stop the flow when the user closes the authorization screen.
     */
    suspend fun awaitUserAuthorization(
        authorization: GithubDeviceAuthorization,
        onPending: (suspend (nextIntervalSeconds: Int) -> Unit)? = null,
    ): GithubUserToken {
        val expiresAt = System.currentTimeMillis() + authorization.expiresInSeconds * 1_000L
        var interval = authorization.pollingIntervalSeconds.coerceAtLeast(1)

        while (System.currentTimeMillis() < expiresAt) {
            delay(interval * 1_000L)
            val response = NetworkClients.client.post("$GITHUB_LOGIN/oauth/access_token") {
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                setBody(
                    FormDataContent(
                        Parameters.build {
                            append("client_id", clientId)
                            append("device_code", authorization.deviceCode)
                            append(
                                "grant_type",
                                "urn:ietf:params:oauth:grant-type:device_code",
                            )
                        },
                    ),
                )
            }
            val body = response.body<GithubOAuthTokenResponse>()
            if (!body.accessToken.isNullOrBlank()) {
                return body.toUserToken()
            }

            when (body.error) {
                "authorization_pending" -> onPending?.invoke(interval)
                "slow_down" -> {
                    interval = (body.interval ?: (interval + 5)).coerceAtLeast(interval + 5)
                    onPending?.invoke(interval)
                }
                "access_denied" -> throw GithubDeviceAuthorizationDenied()
                "expired_token", "token_expired" ->
                    throw GithubDeviceAuthorizationExpired()
                "incorrect_client_credentials" ->
                    throw GithubDeviceFlowException("GitHub App Client ID is incorrect")
                "device_flow_disabled" ->
                    throw GithubDeviceFlowException("Device Flow is not enabled for this GitHub App")
                "incorrect_device_code", "bad_verification_code" ->
                    throw GithubDeviceFlowException("GitHub device code is invalid; start again")
                null -> throw GithubDeviceFlowException(
                    body.errorDescription ?: "GitHub did not return an access token",
                )
                else -> throw GithubDeviceFlowException(
                    body.errorDescription ?: "GitHub authorization failed: ${body.error}",
                )
            }
        }
        throw GithubDeviceAuthorizationExpired()
    }

    /**
     * Device Flow refresh does not require a client secret.
     * GitHub rotates refresh tokens: persist both returned tokens atomically.
     */
    suspend fun refresh(token: GithubUserToken): GithubUserToken {
        val refreshToken = token.refreshToken
            ?: throw GithubDeviceFlowException("No refresh token; GitHub sign-in is required again")
        val response = NetworkClients.client.post("$GITHUB_LOGIN/oauth/access_token") {
            header(HttpHeaders.Accept, ContentType.Application.Json.toString())
            setBody(
                FormDataContent(
                    Parameters.build {
                        append("client_id", clientId)
                        append("grant_type", "refresh_token")
                        append("refresh_token", refreshToken)
                    },
                ),
            )
        }
        val body = response.body<GithubOAuthTokenResponse>()
        if (body.accessToken.isNullOrBlank()) {
            throw GithubDeviceFlowException(
                body.errorDescription ?: "GitHub token refresh failed: ${body.error ?: "unknown error"}",
            )
        }
        return body.toUserToken()
    }

    private fun GithubOAuthTokenResponse.toUserToken(): GithubUserToken {
        val access = accessToken
            ?: throw GithubDeviceFlowException("GitHub returned an empty access token")
        return GithubUserToken(
            accessToken = access,
            accessTokenExpiresInSeconds = expiresIn,
            refreshToken = refreshToken,
            refreshTokenExpiresInSeconds = refreshTokenExpiresIn,
            tokenType = tokenType ?: "bearer",
        )
    }

    private companion object {
        const val GITHUB_LOGIN = "https://github.com/login"
    }
}

data class GithubDeviceAuthorization(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresInSeconds: Int,
    val pollingIntervalSeconds: Int,
)

data class GithubUserToken(
    val accessToken: String,
    val accessTokenExpiresInSeconds: Int?,
    val refreshToken: String?,
    val refreshTokenExpiresInSeconds: Int?,
    val tokenType: String,
)

open class GithubDeviceFlowException(message: String) : Exception(message)

class GithubDeviceAuthorizationDenied :
    GithubDeviceFlowException("GitHub authorization was denied")

class GithubDeviceAuthorizationExpired :
    GithubDeviceFlowException("GitHub verification code expired; request a new code")

@Serializable
private data class GithubDeviceCodeResponse(
    @SerialName("device_code") val deviceCode: String? = null,
    @SerialName("user_code") val userCode: String? = null,
    @SerialName("verification_uri") val verificationUri: String? = null,
    @SerialName("expires_in") val expiresIn: Int? = null,
    val interval: Int? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
)

@Serializable
private data class GithubOAuthTokenResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("expires_in") val expiresIn: Int? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("refresh_token_expires_in") val refreshTokenExpiresIn: Int? = null,
    @SerialName("token_type") val tokenType: String? = null,
    val interval: Int? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
)
