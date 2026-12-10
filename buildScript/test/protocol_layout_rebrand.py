"""Reviewed source/path normalization for protocol data and format relocation."""
import re

PROTOCOLS = {
    "anytls": ("AnyTLSBean", "AnyTLSFmtKt", "buildSingBoxOutboundAnyTLSBean",
               "toUri", "validateAnyTlsShareExtras", "parseAnytls"),
    "shadowtls": ("ShadowTLSBean", "ShadowTLSFmtKt", "buildSingBoxOutboundShadowTLSBean"),
    "config": ("ConfigBean",),
}
MOVES = {
    "proxy/anytls/AnyTLSBean.java": "fmt/anytls/AnyTLSBean.java",
    "proxy/anytls/AnyTLSFmt.kt": "fmt/anytls/AnyTLSFmt.kt",
    "proxy/shadowtls/ShadowTLSBean.java": "fmt/shadowtls/ShadowTLSBean.java",
    "proxy/shadowtls/ShadowTLSFmt.kt": "fmt/shadowtls/ShadowTLSFmt.kt",
    "proxy/config/ConfigBean.java": "fmt/config/ConfigBean.java",
}
ACTIVITIES = {
    "anytls": ("AnyTLSSettingsActivity", "AnyTLSBean"),
    "shadowtls": ("ShadowTLSSettingsActivity", "ShadowTLSBean"),
    "config": ("ConfigSettingActivity", "ConfigBean"),
}

def relocate_protocol_formats(content):
    for old, new in MOVES.items():
        content = content.replace(old, new)
    for name, symbols in PROTOCOLS.items():
        old = "com.niefigger.hub.proxy." + name
        new = "com.niefigger.hub.fmt." + name
        activity, bean = ACTIVITIES[name]
        for symbol in symbols:
            content = re.sub(re.escape(old + "." + symbol) + r"\b", new + "." + symbol, content)
        # A wildcard may have imported both format helpers and the Activity.
        # Retain the Activity explicitly only when the source uses it.
        pattern = r"(?m)^import " + re.escape(old) + r"\.\*(;?)[ \t]*$"
        def wildcard(match):
            suffix = match.group(1)
            lines = ["import " + new + ".*" + suffix]
            if re.search(r"\b" + activity + r"\b", content) and not re.search(
                    r"(?m)^import " + re.escape(old + "." + activity) + r"\b", content):
                lines.append("import " + old + "." + activity + suffix)
            return "\n".join(lines)
        content = re.sub(pattern, wildcard, content)
        package = r"(?m)^package " + re.escape(old) + r"(;?)$"
        if re.search(package, content):
            if re.search(r"(?m)^class " + activity + r"\b", content):
                if not re.search(r"(?m)^import " + re.escape(new + "." + bean) + r"\b", content):
                    content = re.sub(package, lambda m: m.group(0) + "\n\nimport " + new + "." + bean,
                                     content, count=1)
            else:
                content = re.sub(package, lambda m: "package " + new + m.group(1), content, count=1)
    return content
