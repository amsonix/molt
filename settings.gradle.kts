// Maven Central 的 GCS 镜像（Google 官方）。CI 上 repo.maven.apache.org 会按 IP 限流返回
// 429 Too Many Requests，导致依赖/插件解析失败（表现为 "Could not resolve" 甚至
// "Plugin with id ... not found"）。镜像前置命中后就不会再打到限流的源；没命中时
// 仍会回落到 mavenCentral()，不影响正常解析。
// 注意：pluginManagement 必须是本文件的第一个块，所以镜像 URL 在两处内联。
pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "molt"

include(":resource-keep")
include(":plugin")
