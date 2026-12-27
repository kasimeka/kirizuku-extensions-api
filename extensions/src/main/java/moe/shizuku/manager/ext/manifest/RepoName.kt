package moe.shizuku.manager.ext.manifest

/** A GitHub repository, as `owner/name`. */
@JvmInline
value class RepoName private constructor(val value: String) {
    override fun toString(): String = value

    companion object {
        private val PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9._-]{1,100}$")

        fun parse(raw: String): RepoName? =
            if (PATTERN.matches(raw) && raw.substringAfter('/') !in setOf(".", "..")) RepoName(raw)
            else null
    }
}
