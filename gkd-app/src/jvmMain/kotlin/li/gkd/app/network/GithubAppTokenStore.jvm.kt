package li.gkd.app.network

actual object GithubAppTokenStore {
    actual suspend fun load(): GithubUserToken? = null

    actual suspend fun save(token: GithubUserToken) {
        throw UnsupportedOperationException("Secure GitHub token storage is available on Android only")
    }

    actual suspend fun clear() = Unit
}
