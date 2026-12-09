package li.gkd.app.network

import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Uploads snapshot archives to the private staging repository only.
 *
 * This service deliberately has no method for publishing to the public subscription.
 * The access token must be supplied by the caller from secure storage.
 */
class GithubSnapshotUploadService(
    private val owner: String = PRIVATE_OWNER,
    private val repository: String = PRIVATE_REPOSITORY,
) {
    init {
        require(owner == PRIVATE_OWNER && repository == PRIVATE_REPOSITORY) {
            "Snapshot uploads are restricted to the configured private staging repository"
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun upload(
        accessToken: String,
        archiveName: String,
        archiveBytes: ByteArray,
    ): GithubSnapshotUploadResult {
        require(accessToken.isNotBlank()) { "GitHub sign-in is required" }
        require(archiveName.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,119}\\.zip"))) {
            "Invalid snapshot archive name"
        }
        require(archiveBytes.isNotEmpty()) { "Snapshot archive is empty" }
        require(archiveBytes.size <= MAX_ARCHIVE_BYTES) { "Snapshot archive exceeds upload limit" }

        val payload = GithubContentsRequest(
            message = "Upload GKD snapshot: $archiveName",
            content = Base64.encode(archiveBytes),
        )
        val response = NetworkClients.client.put(
            "https://api.github.com/repos/$owner/$repository/contents/incoming/$archiveName",
        ) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Authorization, "Bearer $accessToken")
            header(HttpHeaders.Accept, "application/vnd.github+json")
            header("X-GitHub-Api-Version", "2022-11-28")
            setBody(payload)
        }

        when (response.status) {
            HttpStatusCode.Created, HttpStatusCode.OK -> {
                val body = response.body<GithubContentsResponse>()
                return GithubSnapshotUploadResult(
                    path = body.content?.path ?: "incoming/$archiveName",
                    htmlUrl = body.content?.htmlUrl,
                    sha = body.content?.sha,
                )
            }
            HttpStatusCode.Unauthorized -> throw GithubSnapshotUnauthorizedException()
            HttpStatusCode.Forbidden -> error("GitHub App 未获得私有快照仓库的 Contents 写入权限")
            HttpStatusCode.NotFound -> error("无法访问私有快照仓库，请检查 GitHub App 安装范围")
            HttpStatusCode.Conflict -> error("同名快照已存在；为避免覆盖，上传已停止")
            HttpStatusCode.UnprocessableEntity -> error("GitHub 拒绝该快照文件；请检查文件名或仓库限制")
            else -> error("GitHub 快照上传失败：HTTP ${response.status.value}")
        }
    }

    private companion object {
        const val PRIVATE_OWNER = GithubAppConfig.PRIVATE_OWNER
        const val PRIVATE_REPOSITORY = GithubAppConfig.PRIVATE_SNAPSHOT_REPOSITORY
        const val MAX_ARCHIVE_BYTES = 90 * 1024 * 1024
    }
}

data class GithubSnapshotUploadResult(
    val path: String,
    val htmlUrl: String?,
    val sha: String?,
)

@Serializable
private data class GithubContentsRequest(
    val message: String,
    val content: String,
)

@Serializable
private data class GithubContentsResponse(
    val content: GithubUploadedContent? = null,
)

@Serializable
private data class GithubUploadedContent(
    val path: String? = null,
    val sha: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
)

class GithubSnapshotUnauthorizedException : Exception("GitHub 登录已失效")
