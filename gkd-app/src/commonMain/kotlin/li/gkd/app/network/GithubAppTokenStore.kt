package li.gkd.app.network

/**
 * Persists GitHub user tokens using host-provided secure storage.
 * Android uses an AES-GCM key protected by Android Keystore.
 */
expect object GithubAppTokenStore {
    suspend fun load(): GithubUserToken?
    suspend fun save(token: GithubUserToken)
    suspend fun clear()
}
