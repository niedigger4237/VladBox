plugins {
    kotlin("jvm") version "2.0.21"
}
repositories {
    mavenCentral()
}
dependencies {
    implementation("com.google.code.gson:gson:2.9.0")
    testImplementation("junit:junit:4.13.2")
}
kotlin {
    jvmToolchain(17)
    sourceSets {
        main {
            kotlin.srcDir("../../../app/src/main/java")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootUnderlayIdentity.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootUnderlayAdmission.kt")
        }
        test {
            kotlin.srcDir("../../../app/src/test/java")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootUnderlayIdentityTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootUnderlayAdmissionTest.kt")
        }
    }
}
tasks.test {
    useJUnit()
    filter {
        includeTestsMatching("io.nekohasekai.sagernet.bg.root.RootUnderlay*Test")
        isFailOnNoMatchingTests = true
    }
    testLogging {
        events("passed", "failed", "skipped")
    }
}
