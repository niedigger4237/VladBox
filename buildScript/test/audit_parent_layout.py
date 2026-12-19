"""Exact source and consumer comparisons for reviewed parent-package moves."""

from hashlib import sha256
import re
import subprocess
from architecture_check_runner import source_matches
from reviewed_debt_changes import historical_working_source

from audit_package_structure import PREFIX, ROOT

CHECKPOINT = "8e11498e11005e22e77cb5f5dbec228c1ccbbb27"
MAIN = "app/src/main/java/com/niefigger/hub/"
TEST = "app/src/test/java/com/niefigger/hub/"

MOVES = {
    MAIN + "database/RuleOrderPolicy.kt": (MAIN + "data/route/RuleOrderPolicy.kt", ("RuleOrderPolicy",)),
    TEST + "database/RuleOrderPolicyTest.kt": (TEST + "data/route/RuleOrderPolicyTest.kt", ("RuleOrderPolicyTest",)),
    MAIN + "fmt/RouteConditionValidation.kt": (MAIN + "config/routing/RouteConditionValidation.kt", ("RouteConditionValidation",)),
    TEST + "fmt/RouteConditionValidationTest.kt": (TEST + "config/routing/RouteConditionValidationTest.kt", ("RouteConditionValidationTest",)),
    MAIN + "generator/proton/ProtonConfExporter.kt": (MAIN + "config/wireguard/ProtonConfExporter.kt", ("ProtonConfExporter",)),
    MAIN + "generator/proton/ProtonStructuredExporter.kt": (MAIN + "config/wireguard/ProtonStructuredExporter.kt", ("ProtonStructuredExporter",)),
    MAIN + "generator/warp/WarpConfExporter.kt": (MAIN + "config/wireguard/WarpConfExporter.kt", ("WarpConfExporter",)),
    MAIN + "generator/warp/WarpStructuredExporter.kt": (MAIN + "config/wireguard/WarpStructuredExporter.kt", ("WarpStructuredExporter",)),
    MAIN + "proxy/PreferenceBinding.kt": (
        MAIN + "ui/preferences/PreferenceBinding.kt", ("PreferenceBinding", "Type"),
    ),
    MAIN + "proxy/PreferenceBindingManager.kt": (
        MAIN + "ui/preferences/PreferenceBindingManager.kt", ("PreferenceBindingManager",),
    ),
    MAIN + "utils/JavaUtil.java": (MAIN + "util/JavaUtil.java", ("JavaUtil",)),
    MAIN + "utils/KotlinUtil.kt": (
        MAIN + "util/KotlinUtil.kt",
        ("KB", "MB", "GB", "cleanWebview", "recreate", "getDrawableByName",
         "toBytesString", "listByLineOrComma", "KotlinUtilKt"),
    ),
    MAIN + "utils/Util.kt": (MAIN + "util/Util.kt", ("Util",)),
    MAIN + "utils/V2RayNgCompat.kt": (MAIN + "util/V2RayNgCompat.kt", ("V2RayNgCompat",)),
    MAIN + "utils/CrashHandler.kt": (MAIN + "util/diagnostics/CrashHandler.kt", ("CrashHandler",)),
    MAIN + "utils/PackageCache.kt": (MAIN + "util/android/PackageCache.kt", ("PackageCache",)),
    MAIN + "utils/DefaultNetworkListener.kt": (MAIN + "net/DefaultNetworkListener.kt", ("DefaultNetworkListener",)),
    MAIN + "utils/WebViewUtil.kt": (MAIN + "util/android/WebViewUtil.kt", ("WebViewUtil",)),
    MAIN + "utils/SendLog.kt": (MAIN + "util/diagnostics/SendLog.kt", ("SendLog",)),
    MAIN + "utils/Theme.kt": (MAIN + "util/display/Theme.kt", ("Theme",)),
    MAIN + "utils/Commandline.kt": (MAIN + "util/process/Commandline.kt", ("Commandline",)),
    MAIN + "utils/Subnet.kt": (MAIN + "util/network/Subnet.kt", ("Subnet",)),
    MAIN + "utils/CrashRebirthPolicy.kt": (
        MAIN + "util/diagnostics/CrashRebirthPolicy.kt", ("CrashRebirthPolicy",),
    ),
    TEST + "utils/CrashRebirthPolicyTest.kt": (TEST + "util/diagnostics/CrashRebirthPolicyTest.kt", ()),
    MAIN + "extensions/Browsers.kt": (MAIN + "ui/navigation/Browsers.kt", ("launchCustomTab", "BrowsersKt")),
    MAIN + "extensions/Dialogs.kt": (MAIN + "ui/feedback/Dialogs.kt", ("alert", "tryToShow", "DialogsKt")),
    MAIN + "extensions/DialogPresentation.kt": (
        MAIN + "ui/feedback/DialogPresentation.kt", ("showAllowingStateLoss", "DialogPresentationKt"),
    ),
    MAIN + "extensions/ParcelableCompat.kt": (
        MAIN + "util/android/ParcelableCompat.kt", ("parcelableCompat", "ParcelableCompatKt"),
    ),
    MAIN + "widget/WindowInsetsListeners.kt": (MAIN + "ui/layout/WindowInsetsListeners.kt", ("ListListener",)),
    MAIN + "widget/UndoSnackbarManager.kt": (MAIN + "ui/feedback/UndoSnackbarManager.kt", ("UndoSnackbarManager",)),
    MAIN + "widget/ProfileQrPayload.kt": (MAIN + "ui/qr/ProfileQrPayload.kt", ("ProfileQrPayload",)),
    MAIN + "widget/QrImportPayload.kt": (MAIN + "ui/qr/QrImportPayload.kt", ("QrImportPayload",)),
    MAIN + "widget/QrScanSession.kt": (MAIN + "ui/qr/QrScanSession.kt", ("QrScanSession",)),
    MAIN + "widget/ShareQrCodec.kt": (MAIN + "ui/qr/ShareQrCodec.kt", ("ShareQrCodec",)),
    TEST + "widget/QrImportPayloadTest.kt": (TEST + "ui/qr/QrImportPayloadTest.kt", ()),
    TEST + "widget/QrRoundTripFixture.kt": (TEST + "ui/qr/QrRoundTripFixture.kt", ("QrRoundTripFixture",)),
    TEST + "widget/QrScanSessionTest.kt": (TEST + "ui/qr/QrScanSessionTest.kt", ()),
    TEST + "widget/ShareQrCodecTest.kt": (TEST + "ui/qr/ShareQrCodecTest.kt", ()),
    MAIN + "fmt/ShareParameterValidation.kt": (
        MAIN + "protocol/link/ShareParameterValidation.kt",
        ("requireSingleShareParameters", "shareBoolean", "shareNonNegativeInt", "ShareParameterValidationKt"),
    ),
    MAIN + "generator/common/QuicI1Generator.kt": (MAIN + "protocol/quic/QuicI1Generator.kt", ("QuicI1Generator",)),
    MAIN + "fmt/DnsTargetCatalog.kt": (MAIN + "config/dns/DnsTargetCatalog.kt", ("DnsTargetCatalog",)),
    MAIN + "fmt/DnsPresets.kt": (MAIN + "config/dns/DnsPresets.kt", ("DnsPresets",)),
    MAIN + "group/SubscriptionResponseMetadata.kt": (
        MAIN + "subscription/http/SubscriptionResponseMetadata.kt", ("SubscriptionResponseMetadata",),
    ),
    TEST + "group/SubscriptionResponseMetadataTest.kt": (TEST + "subscription/http/SubscriptionResponseMetadataTest.kt", ()),
    MAIN + "database/GlobalSettingsPolicy.kt": (MAIN + "data/preferences/GlobalSettingsPolicy.kt", ("GlobalSettingsPolicy",)),
    TEST + "database/GlobalSettingsPolicyTest.kt": (TEST + "data/preferences/GlobalSettingsPolicyTest.kt", ()),
    MAIN + "bg/traffic/DashboardTrafficHistory.kt": (
        MAIN + "service/traffic/DashboardTrafficHistory.kt", ("DashboardTrafficHistory", "DashboardTrafficSample"),
    ),
    TEST + "bg/traffic/DashboardTrafficHistoryTest.kt": (
        TEST + "service/traffic/DashboardTrafficHistoryTest.kt", ("DashboardTrafficHistoryTest",),
    ),
    MAIN + "group/SubscriptionClashParser.kt": (MAIN + "subscription/parse/SubscriptionClashParser.kt", ("SubscriptionClashParser",)),
    TEST + "group/SubscriptionClashParserTest.kt": (TEST + "subscription/parse/SubscriptionClashParserTest.kt", ("SubscriptionClashParserTest",)),
    MAIN + "group/SubscriptionFormatParser.kt": (MAIN + "subscription/parse/SubscriptionFormatParser.kt", ("SubscriptionFormatParser",)),
    TEST + "group/SubscriptionFormatParserTest.kt": (TEST + "subscription/parse/SubscriptionFormatParserTest.kt", ("SubscriptionFormatParserTest",)),
    MAIN + "group/SubscriptionJsonParser.kt": (MAIN + "subscription/parse/SubscriptionJsonParser.kt", ("SubscriptionJsonParser",)),
    TEST + "group/SubscriptionJsonParserTest.kt": (TEST + "subscription/parse/SubscriptionJsonParserTest.kt", ("SubscriptionJsonParserTest",)),
    MAIN + "group/SubscriptionAcquisition.kt": (
        MAIN + "subscription/http/SubscriptionAcquisition.kt", ("SubscriptionAcquisition",),
    ),
    MAIN + "group/SubscriptionDependencyPolicy.kt": (
        MAIN + "subscription/refresh/SubscriptionDependencyPolicy.kt", ("SubscriptionDependencyPolicy",),
    ),
    TEST + "group/SubscriptionDependencyPolicyTest.kt": (
        TEST + "subscription/refresh/SubscriptionDependencyPolicyTest.kt", ("SubscriptionDependencyPolicyTest",),
    ),
    MAIN + "group/SubscriptionPreparation.kt": (
        MAIN + "subscription/refresh/SubscriptionPreparation.kt", ("SubscriptionPreparation",),
    ),
    TEST + "group/SubscriptionPreparationTest.kt": (
        TEST + "subscription/refresh/SubscriptionPreparationTest.kt", ("SubscriptionPreparationTest",),
    ),
    MAIN + "group/SubscriptionRefreshAdmission.kt": (
        MAIN + "subscription/refresh/SubscriptionRefreshAdmission.kt", ("SubscriptionRefreshAdmission",),
    ),
    TEST + "group/SubscriptionRefreshAdmissionTest.kt": (
        TEST + "subscription/refresh/SubscriptionRefreshAdmissionTest.kt", ("SubscriptionRefreshAdmissionTest",),
    ),
    MAIN + "group/SubscriptionRefreshLease.kt": (
        MAIN + "subscription/refresh/SubscriptionRefreshLease.kt", ("SubscriptionRefreshLease",),
    ),
    TEST + "group/SubscriptionRefreshLeaseTest.kt": (
        TEST + "subscription/refresh/SubscriptionRefreshLeaseTest.kt", ("SubscriptionRefreshLeaseTest",),
    ),
    MAIN + "group/SubscriptionRefreshMutation.kt": (
        MAIN + "subscription/refresh/SubscriptionRefreshMutation.kt", ("SubscriptionRefreshMutation",),
    ),
    TEST + "group/SubscriptionRefreshMutationTest.kt": (
        TEST + "subscription/refresh/SubscriptionRefreshMutationTest.kt", ("SubscriptionRefreshMutationTest",),
    ),
    MAIN + "group/SubscriptionRefreshPolicy.kt": (
        MAIN + "subscription/refresh/SubscriptionRefreshPolicy.kt", ("SubscriptionRefreshPolicy",),
    ),
    TEST + "group/SubscriptionRefreshPolicyTest.kt": (
        TEST + "subscription/refresh/SubscriptionRefreshPolicyTest.kt", ("SubscriptionRefreshPolicyTest",),
    ),
    MAIN + "group/SubscriptionRemovalValidation.kt": (
        MAIN + "subscription/refresh/SubscriptionRemovalValidation.kt", ("SubscriptionRemovalValidation",),
    ),
    TEST + "group/SubscriptionRemovalValidationTest.kt": (
        TEST + "subscription/refresh/SubscriptionRemovalValidationTest.kt", ("SubscriptionRemovalValidationTest",),
    ),
    MAIN + "group/SubscriptionSchedulePolicy.kt": (
        MAIN + "subscription/schedule/SubscriptionSchedulePolicy.kt", ("SubscriptionSchedulePolicy",),
    ),
    TEST + "group/SubscriptionSchedulePolicyTest.kt": (
        TEST + "subscription/schedule/SubscriptionSchedulePolicyTest.kt", ("SubscriptionSchedulePolicyTest",),
    ),
    MAIN + "bg/traffic/RootTrafficSamplingPolicy.kt": (
        MAIN + "service/traffic/RootTrafficSamplingPolicy.kt", ("RootTrafficSamplingPolicy",),
    ),
    TEST + "bg/traffic/RootTrafficSamplingPolicyTest.kt": (
        TEST + "service/traffic/RootTrafficSamplingPolicyTest.kt", ("RootTrafficSamplingPolicyTest",),
    ),
    MAIN + "bg/traffic/TrafficLedger.kt": (
        MAIN + "service/traffic/TrafficLedger.kt", ("TrafficLedger",),
    ),
    TEST + "bg/traffic/TrafficLedgerTest.kt": (
        TEST + "service/traffic/TrafficLedgerTest.kt", ("TrafficLedgerTest",),
    ),
    MAIN + "bg/traffic/VpnTrafficScreenState.kt": (
        MAIN + "service/traffic/VpnTrafficScreenState.kt", ("VpnTrafficScreenState",),
    ),
    TEST + "bg/traffic/VpnTrafficScreenStateTest.kt": (
        TEST + "service/traffic/VpnTrafficScreenStateTest.kt", ("VpnTrafficScreenStateTest",),
    ),
    MAIN + "fmt/BootstrapDnsPolicy.kt": (MAIN + "config/dns/BootstrapDnsPolicy.kt", ("BootstrapDnsPolicy",)),
    TEST + "fmt/BootstrapDnsPolicyTest.kt": (TEST + "config/dns/BootstrapDnsPolicyTest.kt", ("BootstrapDnsPolicyTest",)),
    MAIN + "fmt/DnsClientTuningPolicy.kt": (MAIN + "config/dns/DnsClientTuningPolicy.kt", ("DnsClientTuningPolicy",)),
    TEST + "fmt/DnsClientTuningPolicyTest.kt": (TEST + "config/dns/DnsClientTuningPolicyTest.kt", ("DnsClientTuningPolicyTest",)),
    MAIN + "fmt/DnsOptimisticPolicy.kt": (MAIN + "config/dns/DnsOptimisticPolicy.kt", ("DnsOptimisticPolicy",)),
    TEST + "fmt/DnsOptimisticPolicyTest.kt": (TEST + "config/dns/DnsOptimisticPolicyTest.kt", ("DnsOptimisticPolicyTest",)),
    MAIN + "fmt/DnsRoutingPolicy.kt": (MAIN + "config/dns/DnsRoutingPolicy.kt", ("DnsRoutingPolicy",)),
    TEST + "fmt/DnsRoutingPolicyTest.kt": (TEST + "config/dns/DnsRoutingPolicyTest.kt", ("DnsRoutingPolicyTest",)),
    MAIN + "fmt/DnsRuleStrategy.kt": (MAIN + "config/dns/DnsRuleStrategy.kt", ("DnsRuleStrategy",)),
    TEST + "fmt/DnsRuleStrategyTest.kt": (TEST + "config/dns/DnsRuleStrategyTest.kt", ("DnsRuleStrategyTest",)),
    MAIN + "fmt/ServerResolverPolicy.kt": (MAIN + "config/dns/ServerResolverPolicy.kt", ("ServerResolverPolicy",)),
    TEST + "fmt/ServerResolverPolicyTest.kt": (TEST + "config/dns/ServerResolverPolicyTest.kt", ("ServerResolverPolicyTest",)),
    MAIN + "database/GroupSelectionPolicy.kt": (MAIN + "data/group/GroupSelectionPolicy.kt", ("GroupSelectionPolicy",)),
    TEST + "database/GroupSelectionPolicyTest.kt": (TEST + "data/group/GroupSelectionPolicyTest.kt", ("GroupSelectionPolicyTest",)),
    MAIN + "database/GroupPersistence.kt": (MAIN + "data/group/GroupPersistence.kt", ("GroupPersistence",)),
    TEST + "database/GroupPersistenceTest.kt": (TEST + "data/group/GroupPersistenceTest.kt", ("GroupPersistenceTest",)),
    MAIN + "database/RoutingRulePersistence.kt": (MAIN + "data/route/RoutingRulePersistence.kt", ("RoutingRulePersistence",)),
    TEST + "database/RoutingRulePersistenceTest.kt": (TEST + "data/route/RoutingRulePersistenceTest.kt", ("RoutingRulePersistenceTest",)),
}
IMPLICIT_CALLERS = {
    MAIN + "fmt/ManagedRouteConditions.kt": ("com.niefigger.hub.config.routing.RouteConditionValidation",),
    MAIN + "fmt/RouteCustomPolicy.kt": ("com.niefigger.hub.config.routing.RouteConditionValidation",),
    TEST + "fmt/ManagedRouteConditionsTest.kt": ("com.niefigger.hub.config.routing.RouteConditionValidation",),
    TEST + "fmt/RouteCustomPolicyTest.kt": ("com.niefigger.hub.config.routing.RouteConditionValidation",),
    MAIN + "generator/proton/ProtonConfExporter.kt": ("com.niefigger.hub.generator.proton.ProtonParser",),
    MAIN + "generator/proton/ProtonStructuredExporter.kt": ("com.niefigger.hub.generator.proton.ProtonParser",),
    MAIN + "generator/warp/WarpConfExporter.kt": ("com.niefigger.hub.generator.warp.WarpRegistration",),
    MAIN + "generator/warp/WarpStructuredExporter.kt": ("com.niefigger.hub.generator.warp.WarpRegistration",),
    MAIN + "generator/proton/ProtonPresets.kt": ("com.niefigger.hub.config.wireguard.ProtonConfExporter",),
    MAIN + "generator/proton/ProtonScreen.kt": ("com.niefigger.hub.config.wireguard.ProtonStructuredExporter",),
    MAIN + "generator/warp/WarpGenerator.kt": (
        "com.niefigger.hub.config.wireguard.WarpConfExporter",
        "com.niefigger.hub.config.wireguard.WarpStructuredExporter",
    ),
    MAIN + "generator/warp/WarpPresets.kt": ("com.niefigger.hub.config.wireguard.WarpConfExporter",),
    MAIN + "generator/warp/WarpScreen.kt": ("com.niefigger.hub.config.wireguard.WarpConfExporter",),
    MAIN + "generator/warp/WarpViewModel.kt": ("com.niefigger.hub.config.wireguard.WarpConfExporter",),
    TEST + "generator/proton/ProtonConfCompatibilityTest.kt": (
        "com.niefigger.hub.config.wireguard.ProtonConfExporter",
        "com.niefigger.hub.config.wireguard.ProtonStructuredExporter",
    ),
    MAIN + "NieFiggerHub.kt": (
        "com.niefigger.hub.util.diagnostics.CrashHandler",
        "com.niefigger.hub.util.android.PackageCache",
        "com.niefigger.hub.net.DefaultNetworkListener",
        "com.niefigger.hub.util.display.Theme",
    ),
    MAIN + "utils/CrashHandler.kt": ("com.niefigger.hub.util.diagnostics.CrashRebirthPolicy",),
    MAIN + "widget/QRCodeDialog.kt": ("com.niefigger.hub.ui.qr.ShareQrCodec",),
    MAIN + "fmt/RouteDnsChoice.kt": ("com.niefigger.hub.config.dns.DnsTargetCatalog",),
    MAIN + "fmt/ManagedDnsRules.kt": ("com.niefigger.hub.config.dns.DnsTargetCatalog",),
    MAIN + "fmt/ConfigBuilder.kt": (
        "com.niefigger.hub.config.routing.RouteConditionValidation",
        "com.niefigger.hub.config.dns.DnsPresets",
        "com.niefigger.hub.config.dns.BootstrapDnsPolicy",
        "com.niefigger.hub.config.dns.DnsClientTuningPolicy",
        "com.niefigger.hub.config.dns.DnsOptimisticPolicy",
        "com.niefigger.hub.config.dns.DnsRoutingPolicy",
        "com.niefigger.hub.config.dns.DnsRuleStrategy",
        "com.niefigger.hub.config.dns.ServerResolverPolicy",
    ),
    MAIN + "group/SubscriptionAcquisition.kt": (
        "com.niefigger.hub.subscription.http.SubscriptionResponseMetadata",
        "com.niefigger.hub.subscription.parse.SubscriptionFormatParser",
    ),
    MAIN + "database/DataStore.kt": (
        "com.niefigger.hub.data.preferences.GlobalSettingsPolicy",
        "com.niefigger.hub.data.group.GroupSelectionPolicy",
    ),
    MAIN + "group/RawUpdater.kt": (
        "com.niefigger.hub.subscription.http.SubscriptionAcquisition",
        "com.niefigger.hub.subscription.parse.SubscriptionClashParser",
        "com.niefigger.hub.subscription.parse.SubscriptionFormatParser",
        "com.niefigger.hub.subscription.parse.SubscriptionJsonParser",
        "com.niefigger.hub.subscription.refresh.SubscriptionPreparation",
        "com.niefigger.hub.subscription.refresh.SubscriptionRefreshAdmission",
        "com.niefigger.hub.subscription.refresh.SubscriptionRefreshMutation",
        "com.niefigger.hub.subscription.refresh.SubscriptionRefreshPolicy",
        "com.niefigger.hub.subscription.refresh.SubscriptionRemovalValidation",
    ),
    MAIN + "group/GroupUpdater.kt": (
        "com.niefigger.hub.subscription.refresh.SubscriptionRefreshLease",
        "com.niefigger.hub.subscription.schedule.SubscriptionSchedulePolicy",
    ),
    MAIN + "fmt/BootstrapDnsPolicy.kt": (
        "com.niefigger.hub.fmt.AbstractBean",
        "com.niefigger.hub.fmt.DnsServerAddress",
    ),
    MAIN + "fmt/DnsRoutingPolicy.kt": (
        "com.niefigger.hub.fmt.DnsServerAddress",
    ),
    MAIN + "fmt/DnsServerFmt.kt": (
        "com.niefigger.hub.config.routing.RouteConditionValidation",
        "com.niefigger.hub.config.dns.BootstrapDnsPolicy",
        "com.niefigger.hub.config.dns.DnsRoutingPolicy",
    ),
    MAIN + "fmt/ManagedConfigReferences.kt": (
        "com.niefigger.hub.config.dns.BootstrapDnsPolicy",
    ),
    MAIN + "fmt/ManagedDnsFinalization.kt": (
        "com.niefigger.hub.config.dns.DnsRuleStrategy",
    ),
    MAIN + "fmt/RouteDerivedDnsRules.kt": (
        "com.niefigger.hub.config.dns.DnsRoutingPolicy",
        "com.niefigger.hub.config.dns.DnsRuleStrategy",
    ),
    TEST + "fmt/BootstrapDnsPolicyTest.kt": (
        "com.niefigger.hub.fmt.AbstractBean",
    ),
    TEST + "fmt/DnsRoutingPolicyTest.kt": (
        "com.niefigger.hub.fmt.TAG_PROXY",
        "com.niefigger.hub.fmt.buildDnsServer",
    ),
    TEST + "fmt/DnsServerAddressTest.kt": (
        "com.niefigger.hub.config.dns.BootstrapDnsPolicy",
        "com.niefigger.hub.config.dns.DnsRoutingPolicy",
    ),
    TEST + "fmt/ManagedDnsFinalizationTest.kt": (
        "com.niefigger.hub.config.dns.DnsRuleStrategy",
    ),
    TEST + "fmt/ManagedInboundPolicyTest.kt": (
        "com.niefigger.hub.config.dns.DnsRuleStrategy",
    ),
    TEST + "fmt/RouteDerivedDnsRulesTest.kt": (
        "com.niefigger.hub.config.routing.RouteConditionValidation",
        "com.niefigger.hub.config.dns.DnsRoutingPolicy",
    ),
    TEST + "fmt/RouteOutboundPolicyTest.kt": (
        "com.niefigger.hub.config.dns.DnsRoutingPolicy",
    ),
    MAIN + "database/GroupManager.kt": (
        "com.niefigger.hub.data.group.GroupPersistence",
    ),
    MAIN + "database/GroupPersistence.kt": (
        "com.niefigger.hub.database.ProxyEntity",
        "com.niefigger.hub.database.ProxyGroup",
    ),
    MAIN + "database/GroupSelectionPolicy.kt": (
        "com.niefigger.hub.database.ProxyGroup",
    ),
    TEST + "database/GroupPersistenceTest.kt": (
        "com.niefigger.hub.database.ProxyEntity",
        "com.niefigger.hub.database.ProxyGroup",
        "com.niefigger.hub.database.SubscriptionBean",
    ),
    TEST + "database/GroupSelectionPolicyTest.kt": (
        "com.niefigger.hub.database.ProxyGroup",
    ),
    MAIN + "database/ProfileManager.kt": (
        "com.niefigger.hub.data.route.RoutingRulePersistence",
        "com.niefigger.hub.data.route.RuleOrderPolicy",
    ),
    MAIN + "database/RouteRuleReset.kt": (
        "com.niefigger.hub.data.route.RoutingRulePersistence",
    ),
    MAIN + "database/RoutingRulePersistence.kt": (
        "com.niefigger.hub.database.HubDatabase",
        "com.niefigger.hub.database.RouteProfiles",
        "com.niefigger.hub.database.RuleEntity",
        "com.niefigger.hub.data.route.RuleOrderPolicy",
    ),
    TEST + "database/RoutingRulePersistenceTest.kt": (
        "com.niefigger.hub.database.RuleEntity",
    ),
    TEST + "database/RouteBoundRuleMutationTest.kt": (
        "com.niefigger.hub.data.route.RoutingRulePersistence",
    ),
    TEST + "group/SubscriptionClashParserTest.kt": ("com.niefigger.hub.group.RawUpdater",),
    TEST + "group/SubscriptionFormatParserTest.kt": ("com.niefigger.hub.group.RawUpdater",),
    TEST + "group/SubscriptionJsonParserTest.kt": ("com.niefigger.hub.group.RawUpdater",),
}
TEXT_SUFFIXES = (".kt", ".kts", ".java", ".xml", ".aidl", ".pro", ".gradle", ".properties", ".sh", ".yml", ".yaml")


def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args], text=True)


def package_for(path):
    relative = path.removeprefix(MAIN).removeprefix(TEST)
    directory = relative.rpartition("/")[0].replace("/", ".")
    return PREFIX + ("." + directory if directory else "")


def current_path(path):
    return GENERATOR_CONFIG_MOVES.get(path, GENERATOR_STATE_MOVES.get(path, GENERATOR_UI_MOVES.get(path, MOVES[path][0] if path in MOVES else path)))


REFERENCES = {
    package_for(old) + "." + symbol: package_for(new) + "." + symbol
    for old, (new, names) in MOVES.items() for symbol in names
}
QUALIFIED = re.compile(r"\b(?:" + "|".join(map(re.escape, REFERENCES)) + r")\b")


# Stage 14.30.2: reviewed diagnostic labels and app-owned notice text.
BRANDING_CHECKPOINT = "6b384d9686a96a3176ecdbf1bcf22fd4dda3293e"
BRANDING_REPLACEMENTS = {
    MAIN + "bg/ProxyService.kt": (("\"SagerNetProxyService\"", "\"NieFiggerHub:Proxy\""), ("\"sagernet:proxy\"", "\"niefiggerhub:proxy\""),),
    MAIN + "bg/RootService.kt": (("\"SagerNetRootService\"", "\"NieFiggerHub:Root\""), ("\"sagernet:root\"", "\"niefiggerhub:root\""),),
    MAIN + "bg/VpnService.kt": (("\"SagerNetVpnService\"", "\"NieFiggerHub:VPN\""), ("\"sagernet:vpn\"", "\"niefiggerhub:vpn\""), ("// address & route & MTU ...... use NB4A GUI config", "// Address, routes and MTU use the app's GUI configuration."), ("// Allow Matsuri itself using VPN.", "// Allow the app itself to use the VPN."),),
    "app/src/main/assets/generator/byedpi-manager/NOTICE.txt": (("VladBox prefixes each imported strategy", "NieFigger Hub prefixes each imported strategy"),),
}


def apply_branding_cleanup(value, path):
    for before, after in BRANDING_REPLACEMENTS.get(path, ()):
        value = value.replace(before, after)
    return value


def verify_branding_cleanup():
    for path, replacements in BRANDING_REPLACEMENTS.items():
        original = git("show", BRANDING_CHECKPOINT + ":" + path)
        for before, after in replacements:
            if original.count(before) != 1 or after in original:
                raise SystemExit("Missing or ambiguous reviewed branding anchor: " + path)
        expected = apply_branding_cleanup(original, path)
        if historical_working_source(path, (ROOT / path).read_text(encoding="utf-8")) != expected:
            raise SystemExit("Branding cleanup changed more than reviewed text: " + path)
    print("Branding cleanup verified: six diagnostic labels, two comments and one app-owned notice; all other source text unchanged")


def apply_parent_moves(value, path):
    value = QUALIFIED.sub(lambda match: REFERENCES[match.group()], value)
    if path == MAIN + "NieFiggerHub.kt":
        value = value.replace("import " + PREFIX + ".utils.*\n", "", 1)
    imports = IMPLICIT_CALLERS.get(path)
    if imports:
        anchor = "package " + package_for(path) + "\n\n"
        if value.count(anchor) != 1:
            raise SystemExit("Missing implicit caller package: " + path)
        value = value.replace(anchor, anchor + "".join("import " + name + "\n" for name in imports), 1)
    if path in MOVES:
        end = ";\n" if path.endswith(".java") else "\n"
        before = "package " + package_for(path) + end
        after = "package " + package_for(current_path(path)) + end
        if value.count(before) != 1:
            raise SystemExit("Missing original package declaration: " + path)
        value = value.replace(before, after, 1)
    return apply_branding_cleanup(value, path)


def reviewed_sources():
    references = [item for name in REFERENCES for item in ("-e", name)]
    output = git("grep", "-l", "-F", *references, CHECKPOINT, "--", "app/src")
    indexed = {line.split(":", 1)[1] for line in output.splitlines()}
    return indexed | MOVES.keys() | IMPLICIT_CALLERS.keys()


# Stage 14.28 replaces the generator behavior at these historically audited
# paths with the reviewed WP Toolkit e1136db port.
GENERATOR_SYNC_SHA256 = {
    "app/src/main/cpp/warp_dpi/byedpi_jni.c":
        "10d38677c6782f7ba08bbe0af6f9b4538fc094b1240acbf77c0a4fa6b843a879",
    "app/src/main/java/com/niefigger/hub/config/wireguard/ProtonConfExporter.kt":
        "095bcab6bbfd8df4d6410d24ae567a4be649c3d517009c8eb66c7651850c6bab",
    "app/src/main/java/com/niefigger/hub/config/wireguard/ProtonStructuredExporter.kt":
        "34b8785fd11a4a33da8e64d6ce50a39f1c48cde9482d08daeb059b36236d147c",
    "app/src/main/java/com/niefigger/hub/config/wireguard/WarpConfExporter.kt":
        "fddc8ac2fe184f714aca087101f5e9e9efc329dce7aa2061bd9a8585a45c3268",
    "app/src/main/java/com/niefigger/hub/config/wireguard/WarpStructuredExporter.kt":
        "b0886f0be6d6a15118db14af61983f6d1454aa6ddb30b1a3b53e0742c7ed8195",
    "app/src/main/java/com/niefigger/hub/generator/proton/ProtonPresets.kt":
        "de0daf9b7d6bde1d3bf422ddf43f899806da2c305308ed793a6b224ad39b6c57",
    "app/src/main/java/com/niefigger/hub/generator/proton/ProtonScreen.kt":
        "9f4e9a80bc022ef3b97eb8a84b16d9c465a74370f96fcfe890b76262db0d82dc",
    "app/src/main/java/com/niefigger/hub/generator/warp/WarpGenerator.kt":
        "aa03621702899001ba485227ebea313b33003927650b6fd9b7bca7ba585a53b9",
    "app/src/main/java/com/niefigger/hub/generator/warp/WarpPresets.kt":
        "cd3aa73d2efc8344c6cff2e77da80a50bb41b1cdbe078e0432158b358822f4f2",
    "app/src/main/java/com/niefigger/hub/generator/warp/WarpScreen.kt":
        "f0d29cb017cc14addab0805154fecaf76d394f86a0daa497f534db93f34f717a",
    "app/src/main/java/com/niefigger/hub/generator/warp/WarpViewModel.kt":
        "98cbbcc8d20ed309817ff785734b847bea2518a98d38ab5a2fe5aabae3b9ed52",
    "app/src/main/java/com/niefigger/hub/ui/NativeProtonFragment.kt":
        "aef52a83b9a443db61e5d698b27eb4cf422a6e3c587feed9f64cad30d66a505a",
    "app/src/main/java/com/niefigger/hub/ui/NativeWarpFragment.kt":
        "3a798c6f1855a1beac2e4783415402736558d46a1f6436b69fafe812d92481b1",
    "app/src/test/java/com/niefigger/hub/generator/proton/ProtonConfCompatibilityTest.kt":
        "1f8f73874ed146374b19d1d6ccbd6c886c2ba40a85fa2af42a2f6aae3eb80eba",
}


# Stage 14.29.1: move the shared validators without changing their behavior.
GENERATOR_VALIDATION_CHECKPOINT = "abcd312c7af5d27515554a84e62985ce8e3fc9ad"
GENERATOR_VALIDATION_PACKAGE = "com.niefigger.hub.config.wireguard.validation"
GENERATOR_VALIDATION_MOVES = {
    MAIN + "generator/common/AwgJunkValidation.kt": MAIN + "config/wireguard/validation/AwgJunkValidation.kt",
    MAIN + "generator/proton/ProtonAwgValidation.kt": MAIN + "config/wireguard/validation/ProtonAwgValidation.kt",
}
GENERATOR_VALIDATION_CALLERS = {
    MAIN + "config/wireguard/ProtonConfExporter.kt",
    MAIN + "config/wireguard/WarpConfExporter.kt",
    MAIN + "config/wireguard/WarpStructuredExporter.kt",
    MAIN + "generator/warp/WarpConfigValidation.kt",
    MAIN + "generator/warp/WarpGenerator.kt",
    TEST + "generator/proton/ProtonAwgConversionTest.kt",
}


def apply_generator_validation_layout(value, path):
    if path in GENERATOR_VALIDATION_MOVES:
        before = "package " + package_for(path) + "\n"
        after = "package " + GENERATOR_VALIDATION_PACKAGE + "\n"
        if value.count(before) != 1:
            raise SystemExit("Missing validator package anchor: " + path)
        return value.replace(before, after, 1)
    value = value.replace("com.niefigger.hub.generator.common.AwgJunkValidation", "com.niefigger.hub.config.wireguard.validation.AwgJunkValidation")
    value = value.replace("com.niefigger.hub.generator.proton.ProtonAwgValidation", "com.niefigger.hub.config.wireguard.validation.ProtonAwgValidation")
    if path == TEST + "generator/proton/ProtonAwgConversionTest.kt":
        anchor = "package " + PREFIX + ".generator.proton\n\n"
        if value.count(anchor) != 1:
            raise SystemExit("Missing validation fixture package anchor: " + path)
        value = value.replace(anchor, anchor + "import " + GENERATOR_VALIDATION_PACKAGE + ".ProtonAwgValidation\n", 1)
    return value


def verify_generator_validation_layout():
    tracked = set(git("ls-files").splitlines())
    baseline = set(GENERATOR_VALIDATION_MOVES) | GENERATOR_VALIDATION_CALLERS
    references = git("grep", "-l", "-w", "-e", "AwgJunkValidation", "-e", "ProtonAwgValidation",
                     GENERATOR_VALIDATION_CHECKPOINT, "--", "app/src")
    actual = {line.split(":", 1)[1] for line in references.splitlines()}
    if actual != baseline:
        raise SystemExit("Unexpected baseline validator consumers: " + str(sorted(actual ^ baseline)))
    for path in sorted(baseline):
        destination = GENERATOR_VALIDATION_MOVES.get(path, path)
        expected = apply_generator_validation_layout(
            git("show", GENERATOR_VALIDATION_CHECKPOINT + ":" + path), path)
        expected = apply_generator_config_layout(expected, destination)
        expected = apply_reviewed_generator_localization(expected, destination)
        destination = GENERATOR_CONFIG_MOVES.get(destination, destination)
        if destination not in tracked or historical_working_source(destination, (ROOT / destination).read_text(encoding="utf-8")) != expected:
            raise SystemExit("Validator layout differs from reviewed source: " + destination)
        if path in GENERATOR_VALIDATION_MOVES and (path in tracked or (ROOT / path).exists()):
            raise SystemExit("Retired validator path remains: " + path)
    for path in sorted(tracked):
        if not path.startswith(("app/src/", "buildScript/", ".github/")) or not path.endswith(TEXT_SUFFIXES):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if "com.niefigger.hub.generator.common.AwgJunkValidation" in value or "com.niefigger.hub.generator.proton.ProtonAwgValidation" in value or any(
                old.split("/java/", 1)[1] in value for old in GENERATOR_VALIDATION_MOVES):
            raise SystemExit("Retired validator reference remains: " + path)
    print("Shared AWG validator layout verified: two sources and six consumers; algorithms unchanged")


# Stages 14.29.2-3: relocate shared presentation and both screens together.
GENERATOR_UI_CHECKPOINT = "2cc6eb1e26a7c19344ebf61ac04fb4f12d350078"
GENERATOR_UI_MOVES = {
    MAIN + "generator/common/AwgEditors.kt": MAIN + "ui/generator/common/AwgEditors.kt",
    MAIN + "generator/common/ConfigurationPreview.kt": MAIN + "ui/generator/common/ConfigurationPreview.kt",
    MAIN + "generator/common/GeneratorComponents.kt": MAIN + "ui/generator/common/GeneratorComponents.kt",
    MAIN + "generator/common/PaddingHeaderEditor.kt": MAIN + "ui/generator/common/PaddingHeaderEditor.kt",
    MAIN + "generator/common/PreviewText.kt": MAIN + "ui/generator/common/PreviewText.kt",
    MAIN + "generator/proton/ProtonScreen.kt": MAIN + "ui/generator/proton/ProtonScreen.kt",
    MAIN + "generator/proton/ProtonEditActions.kt": MAIN + "ui/generator/proton/ProtonEditActions.kt",
    MAIN + "generator/warp/WarpScreen.kt": MAIN + "ui/generator/warp/WarpScreen.kt",
}
GENERATOR_UI_ORIGINS = {destination: source for source, destination in GENERATOR_UI_MOVES.items()}
GENERATOR_UI_CALLERS = {
    MAIN + "ui/NativeProtonFragment.kt",
    MAIN + "ui/NativeWarpFragment.kt",
    TEST + "generator/PreviewTextTest.kt",
}
GENERATOR_UI_IMPORTS = {
    MAIN + "generator/proton/ProtonScreen.kt": ("com.niefigger.hub.generator.proton.ProtonPresets", "com.niefigger.hub.generator.proton.ProtonScreenState", "com.niefigger.hub.generator.proton.ProtonImport", "com.niefigger.hub.generator.proton.ProtonParser",),
    MAIN + "generator/proton/ProtonEditActions.kt": ("com.niefigger.hub.generator.proton.ProtonScreenState",),
    MAIN + "generator/warp/WarpScreen.kt": ("com.niefigger.hub.generator.warp.WarpViewModel", "com.niefigger.hub.generator.warp.WarpGenerator", "com.niefigger.hub.generator.warp.WarpPresets", "com.niefigger.hub.generator.warp.WarpConfigValidation",),
}
GENERATOR_UI_REFERENCES = (
    ("import com.niefigger.hub.generator.common.", "import com.niefigger.hub.ui.generator.common."),
    ("import com.niefigger.hub.generator.proton.ProtonScreen\n", "import com.niefigger.hub.ui.generator.proton.ProtonScreen\n"),
    ("import com.niefigger.hub.generator.proton.ProtonEditActions\n", "import com.niefigger.hub.ui.generator.proton.ProtonEditActions\n"),
    ("import com.niefigger.hub.generator.warp.WarpScreen\n", "import com.niefigger.hub.ui.generator.warp.WarpScreen\n"),
)


def apply_generator_ui_layout(value, path):
    if path in GENERATOR_UI_MOVES:
        before = "package " + package_for(path) + "\n\n"
        after = "package " + package_for(GENERATOR_UI_MOVES[path]) + "\n\n"
        after += "".join("import " + name + "\n" for name in GENERATOR_UI_IMPORTS.get(path, ()))
        if value.count(before) != 1:
            raise SystemExit("Missing generator UI package anchor: " + path)
        value = value.replace(before, after, 1)
    for before, after in GENERATOR_UI_REFERENCES:
        value = value.replace(before, after)
    return value



# Only immutable, individually reviewed commits may advance a reconstructed source.
# Both the historical input and the final working source must still compare exactly.
def replay_reviewed_commit(expected, path, commit):
    before = git("show", commit + "^:" + path)
    if not source_matches(expected, before, path + " (before " + commit[:8] + ")"):
        raise SystemExit("Reviewed commit input differs: " + path + " at " + commit[:8])
    return git("show", commit + ":" + path)


def reviewed_generator_commits(path):
    screen_paths = {
        MAIN + "ui/generator/" + relative for relative in (
            "common/AwgEditors.kt", "common/ConfigurationPreview.kt",
            "common/GeneratorComponents.kt", "common/PaddingHeaderEditor.kt",
            "proton/ProtonScreen.kt", "warp/DpiStrategyEditor.kt",
            "warp/WarpDpiSettingsDialog.kt", "warp/WarpScreen.kt",
        )
    }
    action_paths = {
        MAIN + "ui/" + relative for relative in (
            "NativeProtonFragment.kt", "NativeWarpFragment.kt",
            "generator/common/GeneratorTextActions.kt", "generator/proton/ProtonEditActions.kt",
        )
    }
    commits = []
    if path in screen_paths:
        commits.extend(("d8817d7b60cbe4f7eccf2d98cf05983d6221f861",
                        "e6fa10b247e99c53e84a31dcc63043d8255268fb"))
    if path in action_paths:
        commits.append("a92ae94708c4cc200a145d0c8d2321c3a8119a2e")
    if path in {MAIN + "ui/NativeProtonFragment.kt", MAIN + "ui/NativeWarpFragment.kt"}:
        commits.append("1e9f7cb57526c1ed6895f6a4a67edf307438b764")
    if path in {MAIN + "ui/generator/proton/ProtonScreen.kt", MAIN + "ui/generator/warp/DpiStrategyEditor.kt"}:
        commits.append("2dd35936f50ff9feccce828ef5777088405e35b4")
    return commits


def apply_reviewed_generator_localization(expected, path):
    for commit in reviewed_generator_commits(path):
        expected = replay_reviewed_commit(expected, path, commit)
    return expected


def reverse_reviewed_generator_localization(current, path):
    for commit in reversed(reviewed_generator_commits(path)):
        if not source_matches(current, git("show", commit + ":" + path), path + " (after " + commit[:8] + ")"):
            raise SystemExit("Reviewed generator output differs: " + path)
        current = git("show", commit + "^:" + path)
    return current


def verify_generator_ui_layout():
    tracked = set(git("ls-files").splitlines())
    for path in sorted(set(GENERATOR_UI_MOVES) | GENERATOR_UI_CALLERS):
        destination = GENERATOR_UI_MOVES.get(path, path)
        expected = apply_generator_ui_layout(git("show", GENERATOR_UI_CHECKPOINT + ":" + path), path)
        expected = apply_generator_state_layout(expected, destination)
        expected = apply_generator_document_layout(expected, destination)
        expected = apply_generator_config_layout(expected, destination)
        expected = apply_reviewed_generator_localization(expected, destination)
        if destination not in tracked or not source_matches(historical_working_source(destination, (ROOT / destination).read_text(encoding="utf-8")), expected, destination):
            raise SystemExit("Generator UI layout differs from reviewed source: " + destination)
        if path in GENERATOR_UI_MOVES and (path in tracked or (ROOT / path).exists()):
            raise SystemExit("Retired generator UI path remains: " + path)
    for path in sorted(tracked):
        if not path.startswith(("app/src/", "buildScript/", ".github/")) or not path.endswith(TEXT_SUFFIXES):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if any(before in value for before, _ in GENERATOR_UI_REFERENCES) or any(
                old.split("/java/", 1)[1] in value for old in GENERATOR_UI_MOVES):
            raise SystemExit("Retired generator UI reference remains: " + path)
    print("Generator UI layout verified: eight sources and three consumers; screen and component bodies unchanged")


# Stage 14.29.4: move presentation state and remaining DPI Compose UI.
GENERATOR_STATE_CHECKPOINT = "c3984c16c02b4a0b2403effef45a921f848e040e"
GENERATOR_STATE_MOVES = {
    MAIN + "generator/proton/ProtonScreenState.kt": MAIN + "ui/generator/proton/ProtonScreenState.kt",
    MAIN + "generator/warp/WarpViewModel.kt": MAIN + "ui/generator/warp/WarpViewModel.kt",
    MAIN + "generator/warp/AndroidWarpViewModel.kt": MAIN + "ui/generator/warp/AndroidWarpViewModel.kt",
    MAIN + "generator/warp/DpiStrategyEditor.kt": MAIN + "ui/generator/warp/DpiStrategyEditor.kt",
    MAIN + "generator/warp/WarpDpiSettingsDialog.kt": MAIN + "ui/generator/warp/WarpDpiSettingsDialog.kt",
}
GENERATOR_STATE_ORIGINS = {destination: source for source, destination in GENERATOR_STATE_MOVES.items()}
GENERATOR_STATE_CALLERS = {
    MAIN + "ui/NativeProtonFragment.kt",
    MAIN + "ui/NativeWarpFragment.kt",
    MAIN + "ui/generator/proton/ProtonScreen.kt",
    MAIN + "ui/generator/proton/ProtonEditActions.kt",
    MAIN + "ui/generator/warp/WarpScreen.kt",
    TEST + "generator/proton/ProtonScreenStateTest.kt",
    TEST + "generator/warp/WarpViewModelTest.kt",
}
GENERATOR_STATE_IMPORTS = {
    MAIN + "generator/proton/ProtonScreenState.kt": ("com.niefigger.hub.generator.proton.ProtonParser", "com.niefigger.hub.generator.proton.ProtonPresets",),
    MAIN + "generator/warp/WarpViewModel.kt": ("com.niefigger.hub.generator.warp.DpiStrategySelector", "com.niefigger.hub.generator.warp.WarpRegistration", "com.niefigger.hub.generator.warp.WarpApi", "com.niefigger.hub.generator.warp.WarpGenerator", "com.niefigger.hub.generator.warp.WarpPresets",),
    MAIN + "generator/warp/AndroidWarpViewModel.kt": ("com.niefigger.hub.generator.warp.WarpDpiTransport", "com.niefigger.hub.generator.warp.WarpApi",),
    MAIN + "generator/warp/DpiStrategyEditor.kt": ("com.niefigger.hub.generator.warp.DpiStrategyCatalog", "com.niefigger.hub.generator.warp.DpiStrategySelector", "com.niefigger.hub.generator.warp.DpiStrategyArguments",),
    MAIN + "generator/warp/WarpDpiSettingsDialog.kt": ("com.niefigger.hub.generator.warp.AndroidDpiSettings", "com.niefigger.hub.generator.warp.DpiStrategyCatalog", "com.niefigger.hub.generator.warp.NativeByeDpi",),
    TEST + "generator/proton/ProtonScreenStateTest.kt": ("com.niefigger.hub.ui.generator.proton.ProtonScreenState",),
    TEST + "generator/warp/WarpViewModelTest.kt": ("com.niefigger.hub.ui.generator.warp.WarpViewModel",),
}
GENERATOR_STATE_REFERENCES = {
    MAIN + "ui/NativeProtonFragment.kt": (("import com.niefigger.hub.generator.proton.ProtonScreenState\n", "import com.niefigger.hub.ui.generator.proton.ProtonScreenState\n"),),
    MAIN + "ui/NativeWarpFragment.kt": (("import com.niefigger.hub.generator.warp.AndroidWarpViewModel\n", "import com.niefigger.hub.ui.generator.warp.AndroidWarpViewModel\n"), ("import com.niefigger.hub.generator.warp.WarpDpiSettingsDialog\n", "import com.niefigger.hub.ui.generator.warp.WarpDpiSettingsDialog\n"), ("import com.niefigger.hub.generator.warp.WarpViewModel\n", "import com.niefigger.hub.ui.generator.warp.WarpViewModel\n"),),
    MAIN + "ui/generator/proton/ProtonScreen.kt": (("import com.niefigger.hub.generator.proton.ProtonScreenState\n", ""),),
    MAIN + "ui/generator/proton/ProtonEditActions.kt": (("import com.niefigger.hub.generator.proton.ProtonScreenState\n", ""),),
    MAIN + "ui/generator/warp/WarpScreen.kt": (("import com.niefigger.hub.generator.warp.WarpViewModel\n", ""),),
}


def apply_generator_state_layout(value, path):
    if path in GENERATOR_STATE_MOVES or path in GENERATOR_STATE_IMPORTS:
        before = "package " + package_for(path) + "\n\n"
        after = "package " + package_for(GENERATOR_STATE_MOVES.get(path, path)) + "\n\n"
        after += "".join("import " + name + "\n" for name in GENERATOR_STATE_IMPORTS.get(path, ()))
        if value.count(before) != 1:
            raise SystemExit("Missing generator state package anchor: " + path)
        value = value.replace(before, after, 1)
    for before, after in GENERATOR_STATE_REFERENCES.get(path, ()):
        if value.count(before) != 1:
            raise SystemExit("Missing generator state import anchor: " + path)
        value = value.replace(before, after, 1)
    return value


def verify_generator_state_layout():
    tracked = set(git("ls-files").splitlines())
    baseline = set(GENERATOR_STATE_MOVES) | GENERATOR_STATE_CALLERS
    symbols = ("ProtonScreenState", "WarpViewModel", "AndroidWarpViewModel",
               "DpiStrategyEditor", "WarpDpiSettingsDialog")
    references = git("grep", "-l", "-w", *[item for name in symbols for item in ("-e", name)],
                     GENERATOR_STATE_CHECKPOINT, "--", "app/src")
    actual = {line.split(":", 1)[1] for line in references.splitlines()}
    if actual != baseline:
        raise SystemExit("Unexpected baseline generator state consumers: " + str(sorted(actual ^ baseline)))
    for path in sorted(baseline):
        destination = GENERATOR_STATE_MOVES.get(path, path)
        expected = apply_generator_state_layout(git("show", GENERATOR_STATE_CHECKPOINT + ":" + path), path)
        expected = apply_generator_document_layout(expected, destination)
        expected = apply_generator_config_layout(expected, destination)
        expected = apply_reviewed_generator_localization(expected, destination)
        if destination not in tracked or historical_working_source(destination, (ROOT / destination).read_text(encoding="utf-8")) != expected:
            raise SystemExit("Generator state layout differs from reviewed source: " + destination)
        if path in GENERATOR_STATE_MOVES and (path in tracked or (ROOT / path).exists()):
            raise SystemExit("Retired generator state path remains: " + path)
    retired_names = {package_for(path) + "." + path.rsplit("/", 1)[1].removesuffix(".kt")
                     for path in GENERATOR_STATE_MOVES}
    retired = re.compile(r"\b(?:" + "|".join(map(re.escape, sorted(retired_names))) + r")\b")
    for path in sorted(tracked):
        if not path.startswith(("app/src/", "buildScript/", ".github/")) or not path.endswith(TEXT_SUFFIXES):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if retired.search(value) or any(old.split("/java/", 1)[1] in value for old in GENERATOR_STATE_MOVES):
            raise SystemExit("Retired generator state reference remains: " + path)
    print("Generator state and DPI presentation verified: five sources and seven consumers; lifecycle and UI bodies unchanged")


# Stage 14.29.5: split document actions by owner; preserve all four function bodies.
GENERATOR_DOCUMENT_CHECKPOINT = "a283f345b78b3050c864595dcd8f3831a4adb744"
GENERATOR_DOCUMENT_SOURCE = MAIN + "ui/GeneratorDocumentActions.kt"
GENERATOR_DOCUMENT_CALLERS = {MAIN + "ui/NativeProtonFragment.kt", MAIN + "ui/NativeWarpFragment.kt"}
GENERATOR_DOCUMENT_IMPORTS = ("com.niefigger.hub.ui.generator.common.copyGeneratedConfiguration", "com.niefigger.hub.ui.generator.common.shareGeneratedConfiguration", "com.niefigger.hub.util.documents.writeGeneratedConfiguration", "com.niefigger.hub.data.profile.importGeneratedWireGuard",)
GENERATOR_DOCUMENT_PARTS = (
    (MAIN + "ui/generator/common/GeneratorTextActions.kt", "internal fun Context.copyGeneratedConfiguration", ("android.content.ClipData", "android.content.ClipboardManager", "android.content.Context", "android.content.Intent", "android.os.Build", "android.os.PersistableBundle",)),
    (MAIN + "util/documents/GeneratedConfigurationWriter.kt", "internal fun ContentResolver.writeGeneratedConfiguration", ("android.content.ContentResolver", "android.net.Uri",)),
    (MAIN + "data/profile/GeneratedWireGuardImport.kt", "internal suspend fun importGeneratedWireGuard", ("com.niefigger.hub.database.DataStore", "com.niefigger.hub.database.ProfileManager", "com.niefigger.hub.group.RawUpdater", "kotlinx.coroutines.CancellationException", "kotlinx.coroutines.Dispatchers", "kotlinx.coroutines.withContext",)),
)


def apply_generator_document_layout(value, path):
    if path in GENERATOR_DOCUMENT_CALLERS:
        anchor = "package " + PREFIX + ".ui\n\n"
        if value.count(anchor) != 1:
            raise SystemExit("Missing document action caller package: " + path)
        value = value.replace(anchor, anchor + "".join(
            "import " + name + "\n" for name in GENERATOR_DOCUMENT_IMPORTS), 1)
    return value


def verify_generator_document_layout():
    tracked = set(git("ls-files").splitlines())
    baseline = git("show", GENERATOR_DOCUMENT_CHECKPOINT + ":" + GENERATOR_DOCUMENT_SOURCE)
    if GENERATOR_DOCUMENT_SOURCE in tracked or (ROOT / GENERATOR_DOCUMENT_SOURCE).exists():
        raise SystemExit("Retired generator document actions remain")
    symbols = ("copyGeneratedConfiguration", "shareGeneratedConfiguration",
               "writeGeneratedConfiguration", "importGeneratedWireGuard")
    references = git("grep", "-l", "-w", *[item for name in symbols for item in ("-e", name)],
                     GENERATOR_DOCUMENT_CHECKPOINT, "--", "app/src")
    actual = {line.split(":", 1)[1] for line in references.splitlines()}
    expected_callers = {GENERATOR_DOCUMENT_SOURCE} | GENERATOR_DOCUMENT_CALLERS
    if actual != expected_callers:
        raise SystemExit("Unexpected document action consumers: " + str(sorted(actual ^ expected_callers)))
    for index, (path, anchor, imports) in enumerate(GENERATOR_DOCUMENT_PARTS):
        start = baseline.index(anchor)
        end = baseline.index(GENERATOR_DOCUMENT_PARTS[index + 1][1]) if index + 1 < len(GENERATOR_DOCUMENT_PARTS) else len(baseline)
        expected = "package " + package_for(path) + "\n\n"
        expected += "".join("import " + name + "\n" for name in imports) + "\n"
        expected += baseline[start:end].rstrip() + "\n"
        expected = apply_reviewed_generator_localization(expected, path)
        if path not in tracked or not source_matches(historical_working_source(path, (ROOT / path).read_text(encoding="utf-8")), expected, path):
            raise SystemExit("Generator document action differs from reviewed source: " + path)
    for path in sorted(GENERATOR_DOCUMENT_CALLERS):
        expected = apply_generator_document_layout(
            git("show", GENERATOR_DOCUMENT_CHECKPOINT + ":" + path), path)
        expected = apply_generator_config_layout(expected, path)
        expected = apply_reviewed_generator_localization(expected, path)
        if not source_matches(historical_working_source(path, (ROOT / path).read_text(encoding="utf-8")), expected, path):
            raise SystemExit("Generator document caller differs from reviewed source: " + path)
    print("Generator document actions verified: four unchanged functions in three ownership packages")


# Stage 14.29.6: move pure config inputs to their owner and extract the account model.
GENERATOR_CONFIG_CHECKPOINT = "bc1b7c0d80a3631a1d017297adccb81be6379365"
GENERATOR_CONFIG_MOVES = {
    MAIN + "generator/proton/ProtonImport.kt": MAIN + "config/wireguard/proton/ProtonImport.kt",
    MAIN + "generator/proton/ProtonNetwork.kt": MAIN + "config/wireguard/proton/ProtonNetwork.kt",
    MAIN + "generator/proton/ProtonParser.kt": MAIN + "config/wireguard/proton/ProtonParser.kt",
    MAIN + "generator/warp/WarpConfigValidation.kt": MAIN + "config/wireguard/validation/WarpConfigValidation.kt",
}
GENERATOR_CONFIG_ORIGINS = {destination: source for source, destination in GENERATOR_CONFIG_MOVES.items()}
GENERATOR_CONFIG_CALLERS = {
    MAIN + "config/wireguard/ProtonConfExporter.kt",
    MAIN + "config/wireguard/ProtonStructuredExporter.kt",
    MAIN + "config/wireguard/WarpConfExporter.kt",
    MAIN + "config/wireguard/WarpStructuredExporter.kt",
    MAIN + "generator/warp/WarpGenerator.kt",
    MAIN + "generator/warp/WarpApi.kt",
    MAIN + "generator/warp/WarpDpiTransport.kt",
    MAIN + "generator/warp/WarpRegistration.kt",
    MAIN + "ui/generator/warp/WarpScreen.kt",
    MAIN + "ui/generator/warp/WarpViewModel.kt",
    MAIN + "ui/generator/proton/ProtonScreen.kt",
    MAIN + "ui/generator/proton/ProtonScreenState.kt",
    MAIN + "ui/NativeProtonFragment.kt",
    TEST + "generator/GeneratorRegressionTest.kt",
    TEST + "generator/common/AwgJunkValidationTest.kt",
    TEST + "generator/proton/ProtonAwgConversionTest.kt",
    TEST + "generator/proton/ProtonBatchTest.kt",
    TEST + "generator/proton/ProtonConfCompatibilityTest.kt",
    TEST + "generator/proton/ProtonImportTest.kt",
    TEST + "generator/proton/ProtonNetworkTest.kt",
    TEST + "generator/proton/ProtonParserTest.kt",
    TEST + "generator/proton/ProtonPreservationTest.kt",
    TEST + "generator/proton/ProtonScreenStateTest.kt",
    TEST + "generator/warp/WarpConfigValidationTest.kt",
    TEST + "generator/warp/WarpExportTest.kt",
    TEST + "generator/warp/WarpViewModelTest.kt",
}
GENERATOR_CONFIG_IMPORTS = {
    MAIN + "generator/warp/WarpGenerator.kt": ("com.niefigger.hub.config.wireguard.validation.WarpConfigValidation", "com.niefigger.hub.config.wireguard.model.WarpAccount",),
    MAIN + "generator/warp/WarpApi.kt": ("com.niefigger.hub.config.wireguard.model.WarpAccount",),
    MAIN + "generator/warp/WarpDpiTransport.kt": ("com.niefigger.hub.config.wireguard.model.WarpAccount",),
    MAIN + "generator/warp/WarpRegistration.kt": ("com.niefigger.hub.config.wireguard.model.WarpAccount",),
    TEST + "generator/proton/ProtonAwgConversionTest.kt": ("com.niefigger.hub.config.wireguard.proton.ProtonParser",),
    TEST + "generator/proton/ProtonBatchTest.kt": ("com.niefigger.hub.config.wireguard.proton.ProtonParser", "com.niefigger.hub.config.wireguard.proton.ProtonNetwork",),
    TEST + "generator/proton/ProtonConfCompatibilityTest.kt": ("com.niefigger.hub.config.wireguard.proton.ProtonParser",),
    TEST + "generator/proton/ProtonImportTest.kt": ("com.niefigger.hub.config.wireguard.proton.ProtonImport", "com.niefigger.hub.config.wireguard.proton.ProtonParser",),
    TEST + "generator/proton/ProtonNetworkTest.kt": ("com.niefigger.hub.config.wireguard.proton.ProtonParser", "com.niefigger.hub.config.wireguard.proton.ProtonNetwork",),
    TEST + "generator/proton/ProtonParserTest.kt": ("com.niefigger.hub.config.wireguard.proton.ProtonParser",),
    TEST + "generator/proton/ProtonPreservationTest.kt": ("com.niefigger.hub.config.wireguard.proton.ProtonParser",),
    TEST + "generator/proton/ProtonScreenStateTest.kt": ("com.niefigger.hub.config.wireguard.proton.ProtonParser",),
    TEST + "generator/warp/WarpConfigValidationTest.kt": ("com.niefigger.hub.config.wireguard.validation.WarpConfigValidation",),
    TEST + "generator/warp/WarpExportTest.kt": ("com.niefigger.hub.config.wireguard.model.WarpAccount",),
    TEST + "generator/warp/WarpViewModelTest.kt": ("com.niefigger.hub.config.wireguard.model.WarpAccount",),
}
GENERATOR_CONFIG_REFERENCES = (
    ("import com.niefigger.hub.generator.proton.ProtonImport\n", "import com.niefigger.hub.config.wireguard.proton.ProtonImport\n"),
    ("import com.niefigger.hub.generator.proton.ProtonNetwork\n", "import com.niefigger.hub.config.wireguard.proton.ProtonNetwork\n"),
    ("import com.niefigger.hub.generator.proton.ProtonParser\n", "import com.niefigger.hub.config.wireguard.proton.ProtonParser\n"),
    ("import com.niefigger.hub.generator.warp.WarpConfigValidation\n", "import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation\n"),
)
GENERATOR_CONFIG_REGISTRATION = MAIN + "generator/warp/WarpRegistration.kt"
GENERATOR_CONFIG_ACCOUNT = MAIN + "config/wireguard/model/WarpAccount.kt"
GENERATOR_CONFIG_ACCOUNT_START = "    // Do not use a data class: its generated toString would expose the private key.\n    class Account("
GENERATOR_CONFIG_ACCOUNT_END = "\n\n    fun register("
GENERATOR_CONFIG_OLD_REGISTRATION_IMPORT = "import com.niefigger.hub.generator.warp.WarpRegistration\n"
GENERATOR_CONFIG_ACCOUNT_IMPORT = "import com.niefigger.hub.config.wireguard.model.WarpAccount\n"


def generator_account_class(value):
    start = value.index(GENERATOR_CONFIG_ACCOUNT_START)
    end = value.index(GENERATOR_CONFIG_ACCOUNT_END, start)
    return value[start:end]


def apply_generator_config_layout(value, path):
    if path not in GENERATOR_CONFIG_MOVES and path not in GENERATOR_CONFIG_CALLERS:
        return value
    if path in GENERATOR_CONFIG_MOVES or path in GENERATOR_CONFIG_IMPORTS:
        before = "package " + package_for(path) + "\n\n"
        after = "package " + package_for(GENERATOR_CONFIG_MOVES.get(path, path)) + "\n\n"
        after += "".join("import " + name + "\n" for name in GENERATOR_CONFIG_IMPORTS.get(path, ()))
        if value.count(before) != 1:
            raise SystemExit("Missing config owner package anchor: " + path)
        value = value.replace(before, after, 1)
    for before, after in GENERATOR_CONFIG_REFERENCES:
        value = value.replace(before, after)
    if "WarpRegistration.Account" in value:
        value = value.replace("WarpRegistration.Account", "WarpAccount")
        if GENERATOR_CONFIG_OLD_REGISTRATION_IMPORT in value:
            if re.search(r"\bWarpRegistration\b", value.replace(GENERATOR_CONFIG_OLD_REGISTRATION_IMPORT, "")):
                raise SystemExit("Unexpected registration consumer: " + path)
            value = value.replace(GENERATOR_CONFIG_OLD_REGISTRATION_IMPORT, GENERATOR_CONFIG_ACCOUNT_IMPORT)
    if path == GENERATOR_CONFIG_REGISTRATION:
        original = generator_account_class(value)
        value = value.replace(original + "\n\n", "", 1)
        value = value.replace("): Account {", "): WarpAccount {", 1).replace("return Account(", "return WarpAccount(", 1)
    return value


def verify_generator_config_layout():
    tracked = set(git("ls-files").splitlines())
    baseline = set(GENERATOR_CONFIG_MOVES) | GENERATOR_CONFIG_CALLERS
    patterns = ("ProtonImport", "ProtonNetwork", "ProtonParser", "WarpConfigValidation", r"WarpRegistration\.Account")
    references = git("grep", "-l", "-w", *[item for name in patterns for item in ("-e", name)],
                     GENERATOR_CONFIG_CHECKPOINT, "--", "app/src")
    actual = {line.split(":", 1)[1] for line in references.splitlines()} | {GENERATOR_CONFIG_REGISTRATION}
    if actual != baseline:
        raise SystemExit("Unexpected config owner consumers: " + str(sorted(actual ^ baseline)))
    for path in sorted(baseline):
        destination = GENERATOR_CONFIG_MOVES.get(path, path)
        expected = apply_generator_config_layout(git("show", GENERATOR_CONFIG_CHECKPOINT + ":" + path), path)
        expected = apply_reviewed_generator_localization(expected, destination)
        if destination not in tracked or historical_working_source(destination, (ROOT / destination).read_text(encoding="utf-8")) != expected:
            raise SystemExit("Generator config owner differs from reviewed source: " + destination)
        if path in GENERATOR_CONFIG_MOVES and (path in tracked or (ROOT / path).exists()):
            raise SystemExit("Retired config source remains: " + path)
    registration = git("show", GENERATOR_CONFIG_CHECKPOINT + ":" + GENERATOR_CONFIG_REGISTRATION)
    account = generator_account_class(registration)
    account = "\n".join(line[4:] if line.startswith("    ") else line for line in account.split("\n"))
    account = account.replace("class Account(", "internal class WarpAccount(", 1)
    expected = "package " + package_for(GENERATOR_CONFIG_ACCOUNT) + "\n\n" + account + "\n"
    if GENERATOR_CONFIG_ACCOUNT not in tracked or (ROOT / GENERATOR_CONFIG_ACCOUNT).read_text(encoding="utf-8") != expected:
        raise SystemExit("WARP account model differs from reviewed class")
    retired_names = {package_for(path) + "." + path.rsplit("/", 1)[1].removesuffix(".kt")
                     for path in GENERATOR_CONFIG_MOVES}
    retired = re.compile(r"\b(?:" + "|".join(map(re.escape, sorted(retired_names))) + r"|WarpRegistration\.Account)\b")
    for path in sorted(tracked):
        if not path.startswith(("app/src/", "buildScript/", ".github/")) or not path.endswith(TEXT_SUFFIXES):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if retired.search(value) or any(old.split("/java/", 1)[1] in value for old in GENERATOR_CONFIG_MOVES):
            raise SystemExit("Retired config reference remains: " + path)
        if path.startswith(MAIN + "config/wireguard/") and re.search(r"\bcom\.niefigger\.hub\.generator\.", value):
            raise SystemExit("WireGuard configuration depends on generator: " + path)
    print("Generator configuration ownership verified: four relocations, one account model, no config-to-generator references")


def matches_reviewed_source(path, current, historical):
    current = reverse_reviewed_generator_localization(current, path)
    original = GENERATOR_CONFIG_ORIGINS.get(path, path)
    if original in GENERATOR_CONFIG_MOVES or original in GENERATOR_CONFIG_CALLERS:
        prior = git("show", GENERATOR_CONFIG_CHECKPOINT + ":" + original)
        if current != apply_generator_config_layout(prior, original):
            return False
        current, path = prior, original
    if path in GENERATOR_DOCUMENT_CALLERS:
        prior = git("show", GENERATOR_DOCUMENT_CHECKPOINT + ":" + path)
        if current != apply_generator_document_layout(prior, path):
            return False
        current = prior
    original = GENERATOR_STATE_ORIGINS.get(path, path)
    if original in GENERATOR_STATE_MOVES or original in GENERATOR_STATE_CALLERS:
        prior = git("show", GENERATOR_STATE_CHECKPOINT + ":" + original)
        if current != apply_generator_state_layout(prior, original):
            return False
        current, path = prior, original
    original = GENERATOR_UI_ORIGINS.get(path, path)
    if original in GENERATOR_UI_MOVES or original in GENERATOR_UI_CALLERS:
        prior = git("show", GENERATOR_UI_CHECKPOINT + ":" + original)
        if current != apply_generator_ui_layout(prior, original):
            return False
        current, path = prior, original
    if path in GENERATOR_VALIDATION_CALLERS:
        prior = git("show", GENERATOR_VALIDATION_CHECKPOINT + ":" + path)
        if current != apply_generator_validation_layout(prior, path):
            return False
        current = prior
    digest = GENERATOR_SYNC_SHA256.get(path)
    if digest is None:
        return current == historical
    return current is not None and sha256(current.encode("utf-8")).hexdigest() == digest


HOST_BUILD = "buildScript/test/transport-jvm/build.gradle.kts"


def apply_host_layout(value):
    for old, (new, _) in MOVES.items():
        value = value.replace(old.split("/java/", 1)[1], new.split("/java/", 1)[1])
    return QUALIFIED.sub(lambda match: REFERENCES[match.group()], value)


def reverse_parent_localization(current, path):
    """Undo only reviewed presentation changes before checking the old package move."""
    steps = (
        ("2db5f795054e8cf1f64114d81b53773752e5ecfb", ("ui/AboutFragment.kt",)),
        ("764f414735971d2a597c4e6d3bf0047c1fa5b241", ("ui/NativeSettingsFragment.kt", "ui/SettingsPreferenceFragment.kt", "ui/compose/SettingsScreen.kt", "ui/compose/SettingsTree.kt")),
        ("a92ae94708c4cc200a145d0c8d2321c3a8119a2e", ("ui/DashboardFragment.kt",)),
        ("c7ee307f97cf2280f16ea4df1649c6d54d707dcc", ("ui/DashboardFragment.kt",)),
        ("b42659a5f064461a10ad9ee902b1e2e643f9b523", ("ui/ScannerActivity.kt",)),
        ("4c270bb0201dba30932cc2715c0c8ebfac095a0d", ("bg/ServiceEvents.kt", "ui/AssetsActivity.kt", "ui/BackupFragment.kt", "ui/DnsRulesActivity.kt", "ui/LogcatFragment.kt", "ui/MainActivity.kt", "ui/RouteFragment.kt", "ui/RouteProfilesActivity.kt", "ui/RouteSettingsActivity.kt")),
        ("1e9f7cb57526c1ed6895f6a4a67edf307438b764", ("bg/ServiceEvents.kt", "ui/BackupFragment.kt", "ui/ConfigurationFragment.kt", "ui/GroupFragment.kt", "ui/LogcatFragment.kt", "ui/NativeSettingsFragment.kt", "ui/RouteFragment.kt", "ui/RouteProfilesActivity.kt", "ui/RouteSettingsActivity.kt", "ui/ScannerActivity.kt", "ui/SettingsPreferenceFragment.kt", "ui/profile/ConfigEditActivity.kt", "ui/profile/ProfileSettingsActivity.kt", "ui/profile/StandardV2RaySettingsActivity.kt", "ui/profile/WireGuardSettingsActivity.kt", "ui/qr/ProfileQrPayload.kt", "ui/qr/QrImportPayload.kt", "ui/qr/ShareQrCodec.kt", "widget/QRCodeDialog.kt")),
        ("975533e02a2700d9d08431966a10c386dd791f4d", ("ui/DashboardFragment.kt", "widget/StatsBar.kt")),
        ("2dd35936f50ff9feccce828ef5777088405e35b4", ("bg/ServiceSessionLifecycle.kt", "widget/StatsBar.kt", "ui/compose/SettingsScreen.kt")),
        ("c048a70e8c37209f64a0702a98d6eeb91ed395b8", ("ui/navigation/Browsers.kt",)),
        ("ef4045e845a7ca0f984744f111e8125606372f4d", ("bg/ServiceEvents.kt", "bg/ServiceNotification.kt", "database/ProxyGroup.kt", "database/RuleEntity.kt", "ui/ConfigurationFragment.kt", "ui/DnsRulesActivity.kt", "ui/RouteFragment.kt", "ui/RouteSettingsActivity.kt", "ui/compose/VlessProfileScreen.kt", "widget/AppListPreference.kt")),
        ("a0c4b92b678dc6d8eda03c8167a6d322556e393c", ("ui/RouteSettingsActivity.kt",)),
    )
    for commit, relatives in reversed(steps):
        if path not in {MAIN + relative for relative in relatives}:
            continue
        if not source_matches(current, git("show", commit + ":" + path), path + " (after " + commit[:8] + ")"):
            raise SystemExit("Reviewed parent localization output differs: " + path)
        current = git("show", commit + "^:" + path)
    return current


def verify_parent_layout():
    verify_branding_cleanup()
    verify_generator_validation_layout()
    verify_generator_ui_layout()
    verify_generator_state_layout()
    verify_generator_document_layout()
    verify_generator_config_layout()
    host = apply_host_layout(git("show", CHECKPOINT + ":" + HOST_BUILD))
    if historical_working_source(HOST_BUILD, (ROOT / HOST_BUILD).read_text(encoding="utf-8")) != host:
        raise SystemExit("Host JVM source selection differs from reviewed relocations")
    workflow = (ROOT / ".github/workflows/transport-handover.yml").read_text(encoding="utf-8")
    tracked = set(git("ls-files").splitlines())
    reviewed = reviewed_sources()
    failures = []
    for path in sorted(reviewed):
        destination = current_path(path)
        expected = apply_parent_moves(git("show", CHECKPOINT + ":" + path), path)
        try:
            current = historical_working_source(destination, (ROOT / destination).read_text(encoding="utf-8")) if destination in tracked else None
            if current is not None:
                current = reverse_parent_localization(current, destination)
            if not matches_reviewed_source(destination, current, expected):
                source_matches(current, expected, destination)
                failures.append(destination)
        except SystemExit as exc:
            print("Parent localization failure:", exc)
            failures.append(destination)
        if "- " + destination + "\n" not in workflow:
            raise SystemExit("Missing parent-package regression trigger: " + destination)
        if path in MOVES and (path in tracked or (ROOT / path).exists() or "- " + path + "\n" in workflow):
            raise SystemExit("Retired source path remains: " + path)
    if failures:
        raise SystemExit("Parent-package moves differ from reviewed sources: " + ", ".join(failures))
    retired_paths = {path.split("/java/", 1)[1] for path in MOVES}
    retired_utils = re.compile(r"\bcom[./]niefigger[./]hub[./]utils\b")
    for path in sorted(tracked):
        if not path.startswith(("app/src/", "buildScript/", ".github/")) or not path.endswith(TEXT_SUFFIXES):
            continue
        value = (ROOT / path).read_text(encoding="utf-8")
        if retired_utils.search(value) or QUALIFIED.search(value) or any(old in value for old in retired_paths):
            raise SystemExit("Unreviewed old parent-package reference: " + path)
    print("Parent-package moves verified:", len(MOVES), "source/test owners and",
          len(reviewed - MOVES.keys()), "consumer files")
