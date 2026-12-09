import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Silo (EPUB)"
    versionCode = 1
    contentWarning = ContentWarning.NSFW
    libVersion = "1.6"

    source {
        lang = "all"
        baseUrl {
            custom("http://127.0.0.1:8090")
        }
    }
}

dependencies {
    // Hyoukan's text API, compile-only: the app supplies the real classes, they must not be bundled.
    // The release API variant is named explicitly because the plugin's extensionProvidedClasspath
    // has no build-type attributes to choose between debug and release.
    add("compileOnly", project(path = ":lib:hyoukantext", configuration = "releaseApiElements"))
}
