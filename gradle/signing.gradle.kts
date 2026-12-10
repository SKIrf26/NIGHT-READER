// Shared release signing + versioning. Values come from environment variables
// (set by GitHub Actions secrets) or from keystore.properties in the project root.
import java.util.Properties

val props = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun cfg(key: String): String? = System.getenv(key) ?: props.getProperty(key)

extra["ksFile"] = cfg("NIGHTOWL_KEYSTORE")
extra["ksPass"] = cfg("NIGHTOWL_KEYSTORE_PASSWORD")
extra["ksAlias"] = cfg("NIGHTOWL_KEY_ALIAS")
extra["ksKeyPass"] = cfg("NIGHTOWL_KEY_PASSWORD")
extra["dropboxKey"] = cfg("NIGHTOWL_DROPBOX_APP_KEY") ?: ""
extra["baseVersionCode"] = (System.getenv("NIGHTOWL_BUILD_NUMBER") ?: "1").toInt()
extra["appVersionName"] = "1.0." + (System.getenv("NIGHTOWL_BUILD_NUMBER") ?: "0")
