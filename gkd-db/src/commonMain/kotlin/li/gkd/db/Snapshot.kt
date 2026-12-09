package li.gkd.db

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.PrimaryKey
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Entity(
    tableName = "snapshot",
)
@Serializable
data class Snapshot(
    @PrimaryKey @ColumnInfo(name = "id") override val id: Long,
    @ColumnInfo(name = "app_id") override val appId: String,
    @ColumnInfo(name = "activity_id") override val activityId: String?,
    @ColumnInfo(name = "screen_height") override val screenHeight: Int,
    @ColumnInfo(name = "screen_width") override val screenWidth: Int,
    @ColumnInfo(name = "is_landscape") override val isLandscape: Boolean,
    @ColumnInfo(name = "github_asset_id") val githubAssetId: Int? = null,
    @ColumnInfo(name = "github_repo_path") val githubRepoPath: String? = null,
    @ColumnInfo(name = "github_repo_sha") val githubRepoSha: String? = null,
    @ColumnInfo(name = "github_repo_html_url") val githubRepoHtmlUrl: String? = null,
) : BaseSnapshot {
    @Dao
    interface SnapshotDao {
        @Query("SELECT * FROM snapshot ORDER BY id DESC") suspend fun queryAll(): List<Snapshot>

        @Insert suspend fun insert(vararg users: Snapshot): List<Long>

        @Delete suspend fun delete(vararg users: Snapshot): Int

        @Query("SELECT * FROM snapshot ORDER BY id DESC") fun query(): Flow<List<Snapshot>>

        @Query("UPDATE snapshot SET github_asset_id=null WHERE id = :id")
        suspend fun deleteGithubAssetId(id: Long)

        @Query(
            "UPDATE snapshot SET github_asset_id=:assetId WHERE id=:id AND github_asset_id IS NULL",
        )
        suspend fun markUploadedIfPending(id: Long, assetId: Int): Int

        @Query(
            """
            UPDATE snapshot
            SET github_repo_path=:path,
                github_repo_sha=:sha,
                github_repo_html_url=:htmlUrl
            WHERE id=:id
            """,
        )
        suspend fun markPrivateRepoUploaded(
            id: Long,
            path: String,
            sha: String?,
            htmlUrl: String?,
        ): Int

        @Query(
            """
            UPDATE snapshot
            SET github_repo_path=null,
                github_repo_sha=null,
                github_repo_html_url=null
            WHERE id=:id
            """,
        )
        suspend fun clearPrivateRepoUpload(id: Long): Int

        @Query("SELECT COUNT(*) FROM snapshot") fun count(): Flow<Int>
    }
}
