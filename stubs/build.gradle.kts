// Hidden framework interfaces, needed only to compile. Never packaged: at run time the real ones are used.
plugins { id("com.android.library") }

android {
    namespace = "com.home.umbra.stubs"
    compileSdk = 35
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
