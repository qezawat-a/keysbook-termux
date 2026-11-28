// Root project: only declares plugin versions. The app lives in :keysbook.
// CI runs plain Gradle 8.10 with no wrapper, so versions must be pinned here.
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
