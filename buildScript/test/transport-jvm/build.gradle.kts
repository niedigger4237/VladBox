plugins {
    kotlin("jvm") version "2.0.21"
}
repositories {
    mavenCentral()
}
dependencies {
    implementation("com.google.code.gson:gson:2.9.0")
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}
kotlin {
    jvmToolchain(17)
    sourceSets {
        main {
            kotlin.srcDir("../../../app/src/main/java")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootUnderlayIdentity.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootUnderlayAdmission.kt")
            // Pure Modern DNS policies: no Android SDK or native compilation.
            kotlin.include("io/nekohasekai/sagernet/bg/UpstreamDnsSnapshot.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootSystemDnsPolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/RouteDnsChoice.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsClientTuningPolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsHijackPolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsOptimisticPolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsRuleStrategy.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ModernDnsValidation.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsTargetCatalog.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/LogicalRulePolicy.kt")
            // Route ordering and standalone condition policies.
            kotlin.include("io/nekohasekai/sagernet/database/RuleOrderPolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/RouteConditionValidation.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/RouteAdvancedConditions.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SelectorRoutingPolicy.kt")
            // Standalone chain mapping, counter ownership and polling policies.
            kotlin.include("io/nekohasekai/sagernet/fmt/ChainTrafficMapping.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ChainStatisticsConfig.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/proto/ChainStatisticsSnapshotPolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/ui/ChainStatisticsPollingPolicy.kt")
            // Standalone SRS integrity, source identity and rollback policies.
            kotlin.include("io/nekohasekai/sagernet/fmt/SrsIntegrity.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SrsTransfer.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SrsSourcePolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SrsMetadata.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ManagedSrsReferences.kt")
            kotlin.include("io/nekohasekai/sagernet/database/SrsFileTransaction.kt")
            // ROOT tether identity, DNS admission and service lifecycle policy.
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootTetherDnsPolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootTetherIdentity.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootServiceControlCyclePolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootHealth.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootTetherHealthGate.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/tuic/TuicRelayPolicy.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/hysteria/Hysteria1QuicOptions.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/naive/NaiveMemoryPolicy.kt")
        }
        test {
            kotlin.srcDir("../../../app/src/test/java")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootUnderlayIdentityTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootUnderlayAdmissionTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/UpstreamDnsSnapshotTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootSystemDnsPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/RouteDnsChoiceTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsClientTuningPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsHijackPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsOptimisticPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/DnsRuleStrategyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ModernDnsValidationTest.kt")
            kotlin.include("io/nekohasekai/sagernet/database/RuleOrderPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/RouteConditionValidationTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/RouteAdvancedConditionsTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SelectorRoutingPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ChainTrafficMappingTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ChainStatisticsConfigTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ChainStatisticsPeerFallbackTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ChainStatisticsTransportRegressionTest.kt")
            kotlin.include("io/nekohasekai/sagernet/ui/ChainStatisticsPollingPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SrsIntegrityTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SrsTransferTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SrsSourcePolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/SrsMetadataTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/ManagedSrsReferencesTest.kt")
            kotlin.include("io/nekohasekai/sagernet/database/SrsFileTransactionTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootTetherDnsPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootTetherIdentityTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootServiceControlCyclePolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootHealthTest.kt")
            kotlin.include("io/nekohasekai/sagernet/bg/root/RootTetherHealthGateTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/tuic/TuicRelayPolicyTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/hysteria/Hysteria1QuicOptionsTest.kt")
            kotlin.include("io/nekohasekai/sagernet/fmt/naive/NaiveMemoryPolicyTest.kt")
        }
    }
}
tasks.test {
    useJUnit()
    filter {
        includeTestsMatching("io.nekohasekai.sagernet.bg.root.RootUnderlay*Test")
        includeTestsMatching("io.nekohasekai.sagernet.bg.UpstreamDnsSnapshotTest")
        includeTestsMatching("io.nekohasekai.sagernet.bg.root.RootSystemDnsPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.RouteDnsChoiceTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.DnsClientTuningPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.DnsHijackPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.DnsOptimisticPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.DnsRuleStrategyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.ModernDnsValidationTest")
        includeTestsMatching("io.nekohasekai.sagernet.database.RuleOrderPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.RouteConditionValidationTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.RouteAdvancedConditionsTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.SelectorRoutingPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.ChainTrafficMappingTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.ChainStatisticsConfigTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.ChainStatisticsPeerFallbackTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.ChainStatisticsTransportRegressionTest")
        includeTestsMatching("io.nekohasekai.sagernet.ui.ChainStatisticsPollingPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.SrsIntegrityTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.SrsTransferTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.SrsSourcePolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.SrsMetadataTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.ManagedSrsReferencesTest")
        includeTestsMatching("io.nekohasekai.sagernet.database.SrsFileTransactionTest")
        includeTestsMatching("io.nekohasekai.sagernet.bg.root.RootTetherDnsPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.bg.root.RootTetherIdentityTest")
        includeTestsMatching("io.nekohasekai.sagernet.bg.root.RootServiceControlCyclePolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.bg.root.RootHealthTest")
        includeTestsMatching("io.nekohasekai.sagernet.bg.root.RootTetherHealthGateTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.tuic.TuicRelayPolicyTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.hysteria.Hysteria1QuicOptionsTest")
        includeTestsMatching("io.nekohasekai.sagernet.fmt.naive.NaiveMemoryPolicyTest")
        isFailOnNoMatchingTests = true
    }
    testLogging {
        events("passed", "failed", "skipped")
    }
}
