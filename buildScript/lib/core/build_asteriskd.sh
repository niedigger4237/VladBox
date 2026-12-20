#!/bin/bash
# Builds asteriskd (the root supervisor from Asterisk4Magisk/asteriskd, GPL-3.0) for the root modes
# and drops it into jniLibs as libasteriskd.so. Same flags as the upstream AsteriskBOX build.
set -eo pipefail
source "buildScript/init/env.sh"

ROOT="$(pwd)"
ASTERISKD_TAG=v2.3.2
ASTERISKD_COMMIT=a31fd6dfdbfb515b8c18cc91bc3637b523f0b255
SRC="$ROOT/../asteriskd-src"
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"

if [ ! -d "$SRC/.git" ]; then
  git clone -q --depth 1 --branch "$ASTERISKD_TAG" https://github.com/Asterisk4Magisk/asteriskd "$SRC"
fi
[ "$(git -C "$SRC" rev-parse HEAD)" = "$ASTERISKD_COMMIT" ] || { echo "asteriskd $ASTERISKD_TAG moved: refusing to build"; exit 1; }

# Keep the downstream refresh staging primitive pinned to the same upstream
# revision. Embed its patch so the existing native cache key covers every edit.
ASTERISKD_PATCH=$(mktemp)
ASTERISKD_WORK=$(mktemp -d)
trap 'rm -f "$ASTERISKD_PATCH"; rm -rf "$ASTERISKD_WORK"' EXIT
# Leave any cached checkout untouched. Later hook patches modify lines in
# the base patch, so reverse-apply detection alone cannot safely reuse it.
git -C "$SRC" archive "$ASTERISKD_COMMIT" | tar -x -C "$ASTERISKD_WORK"
SRC="$ASTERISKD_WORK"
cat > "$ASTERISKD_PATCH" <<'NIEFIGER_ASTERISKD_PATCH'
diff --git a/supervisor/supervisor_xtables.c b/supervisor/supervisor_xtables.c
--- a/supervisor/supervisor_xtables.c
+++ b/supervisor/supervisor_xtables.c
@@ -881,6 +881,60 @@
     return -1;
 }
 
+/*
+ * NieFiger: queue a replacement of only the daemon-owned mangle chains for
+ * TPROXY/TUN2SOCKS. The supervisor caller must own the reactor, hold a verified
+ * current rule snapshot, and supply a validated downstream config. No traffic
+ * hooks, routes, processes, DNS enhancement or TC/BPF resources are changed.
+ *
+ * This is a staging primitive, not a control endpoint. The caller must discard
+ * the entire batch on error, commit it once, and verify the new contents before
+ * acknowledging an update. A partial cross-family commit needs rollback or
+ * normal verified lifecycle cleanup.
+ */
+int niefiger_supervisor_queue_tether_chain_refresh(
+    struct asteriskd_system_supervisor *system) {
+    if (system == NULL || !system->rule_commands.active ||
+        !system->rules_runtime.installed || !system->rules_verified ||
+        system->verify_private_rules ||
+        system->loaded_config.config.dns_enhancement ||
+        system->rule_snapshot.phase != SYSTEM_RULE_SNAPSHOT_BEFORE_APPLY)
+        return -1;
+    enum asteriskd_mode mode = system->loaded_config.config.mode;
+    if (mode != ASTERISKD_MODE_TPROXY && mode != ASTERISKD_MODE_TUN2SOCKS)
+        return -1;
+    const struct asteriskd_rule_transaction_plan *plan = &system->rules_runtime.plan;
+    enum asteriskd_chain_id chain_id = mode == ASTERISKD_MODE_TPROXY
+        ? ASTERISKD_CHAIN_TPROXY : ASTERISKD_CHAIN_ROUTING;
+    size_t selected = 0U;
+    /* Validate every selected group before enqueueing any changes. */
+    for (size_t i = 0U; i < plan->private_group_count; ++i) {
+        const struct asteriskd_private_chain_group *group = &plan->private_groups[i];
+        if (group->table != ASTERISKD_IP_TABLE_MANGLE || group->chain_id != chain_id)
+            continue;
+        bool all_present = false, any_present = false;
+        if (!system->rules_runtime.private_cleanup_required[i] ||
+            asteriskd_supervisor_probe_private_group(system, group,
+                &all_present, &any_present) != 0 || !all_present)
+            return -1;
+        ++selected;
+    }
+    if (selected == 0U) return -1;
+    for (size_t i = 0U; i < plan->private_group_count; ++i) {
+        const struct asteriskd_private_chain_group *group = &plan->private_groups[i];
+        if (group->table != ASTERISKD_IP_TABLE_MANGLE || group->chain_id != chain_id)
+            continue;
+        for (size_t n = 0U; n < group->name_count; ++n) {
+            const char *name = group->names[n];
+            if (asteriskd_supervisor_xtables_zero(system, group->family, group->table,
+                    "-F", name, NULL, 0U) != 0 ||
+                system_populate_private_chain(system, group, name) != 0)
+                return -1;
+        }
+    }
+    return 0;
+}
+
 int asteriskd_supervisor_create_private_group(struct asteriskd_system_supervisor *system,
     const struct asteriskd_private_chain_group *group) {
     for (size_t index = 0U; index < group->name_count; ++index) {
diff --git a/supervisor/supervisor.h b/supervisor/supervisor.h
--- a/supervisor/supervisor.h
+++ b/supervisor/supervisor.h
@@ -327,6 +327,10 @@
     enum asteriskd_ip_family family, enum asteriskd_ip_table table,
     const char *operation, const char *chain, const char *const *arguments,
     size_t argument_count);
+/* Stage only existing TPROXY/TUN2SOCKS mangle-chain replacements in an owned batch. */
+int niefiger_supervisor_queue_tether_chain_refresh(
+    struct asteriskd_system_supervisor *system);
+
 int asteriskd_supervisor_create_private_group(struct asteriskd_system_supervisor *system,
     const struct asteriskd_private_chain_group *group);
 int asteriskd_supervisor_verify_private_group_contents(
@@ -446,6 +450,12 @@
     struct asteriskd_system_supervisor *system);
 int asteriskd_supervisor_reconcile_hotspot_tc(struct asteriskd_system_supervisor *system);
 
+/* Refresh exact BPF2SOCKS downstreams while retaining helper and pins. */
+int niefiger_supervisor_refresh_bpf_tether(struct asteriskd_system_supervisor *system,
+    char previous[][ASTERISKD_MAX_INTERFACE_NAME], size_t previous_count);
+int niefiger_supervisor_rtnl_remove_bpf_filter(struct asteriskd_system_supervisor *system,
+    const struct asteriskd_tc_filter_resource *resource);
+
 /* supervisor/supervisor_reconcile.c */
 uint32_t asteriskd_supervisor_rule_categories(const struct asteriskd_config *config);
 void asteriskd_supervisor_reconcile_error(
diff --git a/supervisor/supervisor.c b/supervisor/supervisor.c
--- a/supervisor/supervisor.c
+++ b/supervisor/supervisor.c
@@ -541,6 +541,179 @@
     }
 }
 
+/* App-owned exact downstream refresh. Requests are consumed only by the
+ * reactor, never from inside the control callback or a nested action pump.
+ * Keep boot selectors, DNS enhancement, service-control and IPv6 guard
+ * sessions on their existing lifecycle until those paths support hot changes. */
+#define NF_TETHER_REQUEST "nf-tether-request"
+#define NF_TETHER_ACK "nf-tether-ack"
+#define NF_TETHER_ACK_TMP ".nf-tether-ack.new"
+
+static bool system_nf_tether_allowed(struct asteriskd_system_supervisor *system) {
+    const struct asteriskd_config *c = &system->loaded_config.config;
+    if (c->owner != ASTERISKD_OWNER_BOX ||
+        (c->mode != ASTERISKD_MODE_TPROXY && c->mode != ASTERISKD_MODE_TUN2SOCKS &&
+         c->mode != ASTERISKD_MODE_BPF2SOCKS) ||
+        (c->mode == ASTERISKD_MODE_BPF2SOCKS && (!system->b2s_verified || system->helper_reaped)) ||
+        c->service_control.enabled || c->dns_enhancement || c->disable_system_ipv6 ||
+        !system->runtime->supervising || system->state.phase != ASTERISKD_PHASE_RUNNING ||
+        !system->rules_verified || system->rules_reconciling || system->cleanup_in_progress ||
+        system->shutdown_requested || system->stop_requested)
+        return false;
+    for (size_t i = 0; i < c->hotspot_interface_count; ++i)
+        if (strchr(c->hotspot_interfaces[i], '+') != NULL) return false;
+    return true;
+}
+
+static bool system_nf_tether_pending(struct asteriskd_system_supervisor *system) {
+    if (!system_nf_tether_allowed(system)) return false;
+    struct stat st;
+    return fstatat(system->loaded_config.directory.fd, NF_TETHER_REQUEST, &st,
+        AT_SYMLINK_NOFOLLOW) == 0 && S_ISREG(st.st_mode) && st.st_uid == 0 &&
+        (st.st_mode & 077U) == 0U;
+}
+
+struct nf_tether_request {
+    char token[33];
+    char names[ASTERISKD_MAX_INTERFACES][ASTERISKD_MAX_INTERFACE_NAME];
+    unsigned indices[ASTERISKD_MAX_INTERFACES];
+    size_t count;
+};
+
+static bool system_nf_tether_links_current(const struct nf_tether_request *r) {
+    for (size_t i = 0; i < r->count; ++i)
+        if (if_nametoindex(r->names[i]) != r->indices[i]) return false;
+    return true;
+}
+
+static bool system_nf_tether_read(struct asteriskd_system_supervisor *system,
+    struct nf_tether_request *r) {
+    int dir = system->loaded_config.directory.fd;
+    int fd = openat(dir, NF_TETHER_REQUEST, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
+    if (fd < 0) return false;
+    struct stat st;
+    char buf[4096];
+    bool ok = fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && st.st_uid == 0 &&
+        (st.st_mode & 077U) == 0U && st.st_size > 0 && st.st_size < (off_t)sizeof(buf);
+    size_t used = 0;
+    if (ok) {
+        while (used < (size_t)st.st_size) {
+            ssize_t n = read(fd, buf + used, (size_t)st.st_size - used);
+            if (n < 0 && errno == EINTR) continue;
+            if (n <= 0) { ok = false; break; }
+            used += (size_t)n;
+        }
+    }
+    (void)close(fd);
+    if (unlinkat(dir, NF_TETHER_REQUEST, 0) != 0) return false;
+    if (!ok || memchr(buf, '\0', used) != NULL) return false;
+    buf[used] = '\0';
+    memset(r, 0, sizeof(*r));
+    char *save = NULL;
+    char *pid = strtok_r(buf, " \n", &save);
+    char *token = strtok_r(NULL, " \n", &save);
+    char expected_pid[32];
+    (void)snprintf(expected_pid, sizeof(expected_pid), "%ld", (long)getpid());
+    if (pid == NULL || strcmp(pid, expected_pid) != 0 || token == NULL ||
+        strlen(token) != 32U || strspn(token, "0123456789abcdef") != 32U) return false;
+    memcpy(r->token, token, 33U);
+    const struct asteriskd_config *c = &system->loaded_config.config;
+    for (char *item = strtok_r(NULL, " \n", &save); item != NULL;
+         item = strtok_r(NULL, " \n", &save)) {
+        char *sep = strchr(item, ':');
+        if (sep == NULL || r->count >= ASTERISKD_MAX_INTERFACES) return false;
+        *sep++ = '\0';
+        if (!asteriskd_interface_selector_valid(item) || strchr(item, '+') != NULL ||
+            strcmp(item, ".") == 0 || strcmp(item, "..") == 0 ||
+            strcmp(item, "lo") == 0 || strcmp(item, "asterisk0") == 0 ||
+            strcmp(item, "hevtun0") == 0) return false;
+        for (size_t i = 0; i < c->ignored_interface_count; ++i)
+            if (asteriskd_interface_matches_selector(item, c->ignored_interfaces[i])) return false;
+        for (size_t i = 0; i < c->virtual_interface_count; ++i)
+            if (strcmp(item, c->virtual_interfaces[i]) == 0) return false;
+        for (size_t i = 0; i < r->count; ++i)
+            if (strcmp(item, r->names[i]) == 0) return false;
+        if (*sep == '\0' || strspn(sep, "0123456789") != strlen(sep)) return false;
+        errno = 0;
+        unsigned long index = strtoul(sep, NULL, 10);
+        if (errno != 0 || index == 0 || index > UINT_MAX ||
+            if_nametoindex(item) != (unsigned)index) return false;
+        (void)snprintf(r->names[r->count], sizeof(r->names[r->count]), "%s", item);
+        r->indices[r->count++] = (unsigned)index;
+    }
+    return true;
+}
+
+static void system_nf_tether_ack(struct asteriskd_system_supervisor *system,
+    const struct nf_tether_request *r, const char *result) {
+    int dir = system->loaded_config.directory.fd;
+    (void)unlinkat(dir, NF_TETHER_ACK_TMP, 0);
+    int fd = openat(dir, NF_TETHER_ACK_TMP,
+        O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
+    if (fd < 0) return;
+    char line[64];
+    int len = snprintf(line, sizeof(line), "%s %s\n", r->token, result);
+    bool ok = len > 0 && (size_t)len < sizeof(line) &&
+        write(fd, line, (size_t)len) == (ssize_t)len;
+    if (close(fd) != 0) ok = false;
+    if (ok && renameat(dir, NF_TETHER_ACK_TMP, dir, NF_TETHER_ACK) == 0) return;
+    (void)unlinkat(dir, NF_TETHER_ACK_TMP, 0);
+}
+
+static int system_nf_tether_replace(struct asteriskd_system_supervisor *system) {
+    int rc = -1;
+    if (asteriskd_supervisor_capture_local_address_snapshot(system) == 0 &&
+        asteriskd_supervisor_rule_snapshot_capture(system, &system->rules_runtime.plan,
+            SYSTEM_RULE_SNAPSHOT_BEFORE_APPLY) == 0 &&
+        asteriskd_supervisor_rule_batch_begin(&system->rule_commands) == 0 &&
+        niefiger_supervisor_queue_tether_chain_refresh(system) == 0 &&
+        asteriskd_supervisor_rule_batch_flush(system) == 0) rc = 0;
+    asteriskd_supervisor_rule_batch_destroy(&system->rule_commands);
+    asteriskd_supervisor_rule_snapshot_destroy(&system->rule_snapshot);
+    if (rc == 0 && (asteriskd_supervisor_rule_snapshot_capture(system,
+            &system->rules_runtime.plan, SYSTEM_RULE_SNAPSHOT_AFTER_APPLY) != 0 ||
+        asteriskd_rules_verify(&system->rules_runtime, &system->rules_backend) != 0)) rc = -1;
+    asteriskd_supervisor_rule_snapshot_destroy(&system->rule_snapshot);
+    asteriskd_supervisor_clear_local_address_snapshot(system);
+    return rc;
+}
+
+/* Called after the ordinary reconcile verified the previous rules. If a
+ * table commit or verification fails, restore the old exact selectors and
+ * verify both families again. Unconfirmed rollback is a lifecycle failure. */
+static int system_nf_tether_refresh(struct asteriskd_system_supervisor *system) {
+    if (!system_nf_tether_pending(system)) return 0;
+    struct nf_tether_request r;
+    if (!system_nf_tether_read(system, &r)) return 0;
+    struct asteriskd_config *c = &system->loaded_config.config;
+    char previous[ASTERISKD_MAX_INTERFACES][ASTERISKD_MAX_INTERFACE_NAME];
+    memcpy(previous, c->hotspot_interfaces, sizeof(previous));
+    size_t previous_count = c->hotspot_interface_count;
+    system->rules_reconciling = true;
+    memcpy(c->hotspot_interfaces, r.names, sizeof(r.names));
+    c->hotspot_interface_count = r.count;
+    bool bpf = c->mode == ASTERISKD_MODE_BPF2SOCKS;
+    int rc = bpf ? niefiger_supervisor_refresh_bpf_tether(system, previous, previous_count)
+                 : system_nf_tether_replace(system);
+    if (rc == 0 && system_nf_tether_links_current(&r) &&
+        (bpf || asteriskd_supervisor_reconcile_hotspot_tc(system) == 0)) {
+        system->rules_reconciling = false;
+        system_nf_tether_ack(system, &r, "applied");
+        return 0;
+    }
+    memcpy(c->hotspot_interfaces, previous, sizeof(previous));
+    c->hotspot_interface_count = previous_count;
+    rc = bpf ? niefiger_supervisor_refresh_bpf_tether(system, r.names, r.count)
+             : system_nf_tether_replace(system);
+    system->rules_reconciling = false;
+    if (rc != 0) {
+        system->rules_verified = false;
+        return -1;
+    }
+    system_nf_tether_ack(system, &r, "rejected");
+    return 0;
+}
+
 static int system_runtime_dispatch(void *opaque, const struct asteriskd_poll_source *source,
     short ready, struct asteriskd_runtime_delta *delta) {
     struct asteriskd_system_supervisor *system = opaque;
@@ -622,6 +795,9 @@
                 "WiFi event dispatch failed");
         }
     }
+    if ((source->kind == ASTERISKD_POLL_CONTROL_CLIENT ||
+         source->kind == ASTERISKD_POLL_CONTROL_LISTENER) && system_nf_tether_pending(system))
+        delta->flags |= ASTERISKD_DELTA_RECONCILE_DUE;
     system_service_take_actions(system, delta);
     if (system->stop_requested &&
         (delta->flags & ASTERISKD_DELTA_STOP_REQUESTED) == 0U) {
@@ -1187,7 +1363,8 @@
         }
         return -1;
     }
-    system->rules_verified = true;
+    system->rules_verified = true;
+    if (system_nf_tether_refresh(system) != 0) return -1;
     if (asteriskd_mode_core_managed(system->loaded_config.config.mode)) {
         *active = false;
         *generation = 0U;
diff --git a/supervisor/supervisor_rtnl.c b/supervisor/supervisor_rtnl.c
--- a/supervisor/supervisor_rtnl.c
+++ b/supervisor/supervisor_rtnl.c
@@ -861,4 +861,35 @@
     return result == 0 ? 0 : -1;
 }
 
+/* Delete only the previously verified BPF filter at an exact ifindex. */
+int niefiger_supervisor_rtnl_remove_bpf_filter(struct asteriskd_system_supervisor *system,
+    const struct asteriskd_tc_filter_resource *resource) {
+    if (system == NULL || resource == NULL || resource->interface_index == 0U ||
+        asteriskd_supervisor_interface_state(resource->interface_name,
+            resource->interface_index) != 0) return -1;
+    uint32_t parent = resource->direction == ASTERISKD_TC_DIRECTION_INGRESS
+        ? ASTERISKD_TC_PARENT_CLSACT_INGRESS
+        : resource->direction == ASTERISKD_TC_DIRECTION_EGRESS
+            ? ASTERISKD_TC_PARENT_CLSACT_EGRESS : 0U;
+    if (parent == 0U) return -1;
+    struct rtnl_request request;
+    memset(&request, 0, sizeof(request));
+    request.header.nlmsg_len = NLMSG_LENGTH(sizeof(struct tcmsg));
+    request.header.nlmsg_type = RTM_DELTFILTER;
+    request.header.nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK;
+    request.body.filter.tcm_family = AF_UNSPEC;
+    request.body.filter.tcm_ifindex = (int)resource->interface_index;
+    request.body.filter.tcm_parent = parent;
+    request.body.filter.tcm_info = TC_H_MAKE(ASTERISKD_HOTSPOT_TC_PRIORITY << 16U,
+        htons((uint16_t)ASTERISKD_ETH_PROTOCOL_ALL));
+    request.body.filter.tcm_handle = ASTERISKD_HOTSPOT_TC_HANDLE;
+    if (rtnl_attribute_add(&request, TCA_KIND, "bpf", sizeof("bpf")) != 0) return -1;
+    int fd = rtnl_open();
+    if (fd < 0) return -1;
+    int rc = rtnl_transact(fd, &request.header, NULL, NULL);
+    (void)close(fd);
+    if (rc > 0) rtnl_record_error(system, rc);
+    return rc == 0 ? 0 : -1;
+}
+
 #endif
diff --git a/supervisor/supervisor_network.c b/supervisor/supervisor_network.c
--- a/supervisor/supervisor_network.c
+++ b/supervisor/supervisor_network.c
@@ -573,4 +573,79 @@
     return result;
 }
 
+/* Never delete the shared clsact or a foreign filter. Use the live helper's
+ * verified pin identities and verify detachment after the kernel ACK. */
+static int system_nf_detach_bpf_interface(struct asteriskd_system_supervisor *system,
+    const char *name, uint32_t index) {
+    for (unsigned i = 0; i < 2U; ++i) {
+        bool ingress = i == 0U;
+        struct asteriskd_tc_filter_resource f = {0};
+        f.interface_index = index;
+        f.direction = ingress ? ASTERISKD_TC_DIRECTION_INGRESS : ASTERISKD_TC_DIRECTION_EGRESS;
+        f.filter_id = ingress ? ASTERISKD_FILTER_HOTSPOT_INGRESS : ASTERISKD_FILTER_HOTSPOT_EGRESS;
+        f.program_id = ingress ? ASTERISKD_PROGRAM_BPF2SOCKS_INGRESS : ASTERISKD_PROGRAM_BPF2SOCKS_EGRESS;
+        (void)snprintf(f.interface_name, sizeof(f.interface_name), "%s", name);
+        enum asteriskd_pin_id pin = ingress ? ASTERISKD_PIN_BPF2SOCKS_TC_INGRESS
+                                           : ASTERISKD_PIN_BPF2SOCKS_TC_EGRESS;
+        if (asteriskd_supervisor_verified_pin_id(system, pin) == 0U) return -1;
+        int link = asteriskd_supervisor_interface_state(name, index);
+        if (link == 1) return 0;
+        if (link != 0) return -1;
+        enum asteriskd_rules_slot_state state = ASTERISKD_RULES_SLOT_FOREIGN;
+        if (asteriskd_supervisor_tc_probe_filter(system, &f, &state) != 0) {
+            if (asteriskd_supervisor_interface_state(name, index) == 1) return 0;
+            return -1;
+        }
+        if (state != ASTERISKD_RULES_SLOT_OWNED) continue;
+        int removed = niefiger_supervisor_rtnl_remove_bpf_filter(system, &f);
+        link = asteriskd_supervisor_interface_state(name, index);
+        if (link == 1) return 0;
+        if (link != 0 || removed != 0 ||
+            asteriskd_supervisor_tc_probe_filter(system, &f, &state) != 0 ||
+            state == ASTERISKD_RULES_SLOT_OWNED) return -1;
+    }
+    return 0;
+}
+
+int niefiger_supervisor_refresh_bpf_tether(struct asteriskd_system_supervisor *system,
+    char previous[][ASTERISKD_MAX_INTERFACE_NAME], size_t previous_count) {
+    if (system == NULL || !system->b2s_verified || system->helper_reaped ||
+        system->loaded_config.config.mode != ASTERISKD_MODE_BPF2SOCKS ||
+        previous_count > ASTERISKD_MAX_INTERFACES) return -1;
+    const struct asteriskd_config *c = &system->loaded_config.config;
+    for (size_t i = 0; i < previous_count; ++i) {
+        if (system_hotspot_interface_selected(c, previous[i])) continue;
+        uint32_t index = 0U;
+        int found = system_interface_index(previous[i], &index);
+        if (found == 1) continue;
+        if (found != 0 || system_nf_detach_bpf_interface(system, previous[i], index) != 0)
+            return -1;
+    }
+    /* Restore only recorded route_localnet values for deselected links.
+     * The journal distinguishes removed/replaced ifindices. */
+    struct asteriskd_effect_journal *journal = &system->volatile_effects;
+    struct asteriskd_effect_backend backend = asteriskd_supervisor_effect_backend(system);
+    for (size_t i = journal->count; i > 0U; --i) {
+        struct asteriskd_effect e = journal->entries[i - 1U];
+        if (e.kind != ASTERISKD_EFFECT_SYSCTL ||
+            e.resource.sysctl.sysctl_id != ASTERISKD_SYSCTL_ROUTE_LOCALNET ||
+            e.resource.sysctl.interface_index == 0U ||
+            system_hotspot_interface_selected(c, e.resource.sysctl.interface_name)) continue;
+        char error[128U];
+        if (asteriskd_effect_journal_restore(journal, &e, &backend, error, sizeof(error)) != 0)
+            return -1;
+    }
+    if (asteriskd_supervisor_reconcile_b2s_local_maps(system) != 0 ||
+        asteriskd_supervisor_reconcile_hotspot_tc(system) != 0) return -1;
+    /* Explicitly probe selected links, even if absent from getifaddrs. */
+    for (size_t i = 0; i < c->hotspot_interface_count; ++i) {
+        uint32_t index = 0U;
+        int found = system_interface_index(c->hotspot_interfaces[i], &index);
+        if (found == 1) continue; /* Rollback can include a vanished old link. */
+        if (found != 0 || system_reconcile_hotspot_tc_interface(system,
+                c->hotspot_interfaces[i], index) != 0) return -1;
+    }
+    return 0;
+}
+
 #endif
diff --git a/runtime/lifecycle.c b/runtime/lifecycle.c
--- a/runtime/lifecycle.c
+++ b/runtime/lifecycle.c
@@ -147,12 +147,13 @@
     try_inverse(lifecycle, &lifecycle->matcher, backend->stop_matcher);
     try_inverse(lifecycle, &lifecycle->helper, backend->stop_helper);
     try_inverse(lifecycle, &lifecycle->core, backend->stop_core);
-    if (backend->restore_best_effort != NULL) {
-        (void)backend->restore_best_effort(context);
-    }
-    try_inverse(lifecycle, &lifecycle->acquire, backend->release);
-    lifecycle->starting = false;
-    bool remains = lifecycle->traffic_may_be_active || lifecycle->rules.cleanup_required ||
+    /* A failed restoration is a remaining cleanup obligation. Do not
+     * advertise STOPPED or allow a service-control cycle to discard it. */
+    bool restore_failed = backend->restore_best_effort != NULL &&
+        backend->restore_best_effort(context) != 0;
+    if (!restore_failed) try_inverse(lifecycle, &lifecycle->acquire, backend->release);
+    lifecycle->starting = false;
+    bool remains = restore_failed || lifecycle->traffic_may_be_active || lifecycle->rules.cleanup_required ||
         lifecycle->network.cleanup_required || lifecycle->matcher.cleanup_required ||
         lifecycle->helper.cleanup_required || lifecycle->core.cleanup_required ||
         lifecycle->acquire.cleanup_required;
diff --git a/resources/effect_journal.c b/resources/effect_journal.c
--- a/resources/effect_journal.c
+++ b/resources/effect_journal.c
@@ -160,10 +160,34 @@
             return result;
         }
     }
-    result = backend->apply(backend->context, &candidate, error, error_size);
-    if (result != 0) {
-        return result;
-    }
+    /* A sysctl write can change the kernel value even when the caller
+     * receives an error. Journal the original before attempting the write. */
+    if (candidate.kind == ASTERISKD_EFFECT_SYSCTL) {
+        if (existing_index == journal->count) ++journal->count;
+        journal->entries[existing_index] = candidate;
+        result = backend->apply(backend->context, &candidate, error, error_size);
+        if (result == 0) {
+            result = backend->verify_applied(backend->context, &candidate, error, error_size);
+        }
+        if (result != 0) {
+            char cleanup_error[128U] = {0};
+            /* Already restored (or old interface gone): no write needed.
+             * Otherwise try undo, but retain the entry unless verified. */
+            if (backend->verify_restored(backend->context, &candidate,
+                    cleanup_error, sizeof(cleanup_error)) == 0 ||
+                (backend->undo(backend->context, &candidate,
+                    cleanup_error, sizeof(cleanup_error)) == 0 &&
+                 backend->verify_restored(backend->context, &candidate,
+                    cleanup_error, sizeof(cleanup_error)) == 0)) {
+                effect_remove(journal, existing_index);
+            }
+        }
+        return result;
+    }
+    result = backend->apply(backend->context, &candidate, error, error_size);
+    if (result != 0) {
+        return result;
+    }
     result = backend->verify_applied(
         backend->context, &candidate, error, error_size);
     if (result != 0) {
NIEFIGER_ASTERISKD_PATCH
if git -C "$SRC" apply --reverse --check "$ASTERISKD_PATCH" >/dev/null 2>&1; then
  echo "asteriskd tether staging patch already applied"
else
  git -C "$SRC" apply --check "$ASTERISKD_PATCH"
  git -C "$SRC" apply "$ASTERISKD_PATCH"
fi

# Scoped TPROXY and HEV DNS interception. Exact anchors are checked against the pinned
# source, including when a cached checkout has already received the patch.
python3 - "$SRC" <<'NF_TETHER_DNS_PATCH'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
replacements = [["asteriskd.h","    bool enable_local_dns;\n    bool dns_enhancement;","    bool enable_local_dns;\n    bool nf_tether_dns_hijack;\n    bool dns_enhancement;"],["core/config.c","        \"bypassPrivateCidrs\", \"appPolicy\",\n    };\n    size_t values[11];\n    if (object_fields(document, object, names, 11U, values) != 0 ||","        \"bypassPrivateCidrs\", \"appPolicy\", \"nfTetherDnsHijack\",\n    };\n    size_t values[12];\n    // Older published boot configs keep their exact original field set.\n    size_t fields = document->tokens[object].child_count == 12U ? 12U : 11U;\n    if (object_fields(document, object, names, fields, values) != 0 ||"],["core/config.c","    return parse_policy(document, values[10], config);\n}","    if (fields == 12U && parse_bool(document, values[11], &config->nf_tether_dns_hijack) != 0)\n        return -1;\n    return parse_policy(document, values[10], config);\n}"],["core/config.c","    if (asteriskd_mode_core_managed(config->mode) &&\n        (config->enable_local_dns","    if (config->nf_tether_dns_hijack) {\n        if (config->owner != ASTERISKD_OWNER_BOX || (config->mode != ASTERISKD_MODE_TPROXY &&\n             config->mode != ASTERISKD_MODE_TUN2SOCKS) ||\n            config->enable_local_dns || config->dns_enhancement) return -1;\n        for (size_t i = 0; i < config->hotspot_interface_count; ++i) {\n            const char *name = config->hotspot_interfaces[i];\n            if (strchr(name, '+') != NULL || strcmp(name, \"lo\") == 0 ||\n                strcmp(name, \"asterisk0\") == 0 || strcmp(name, \"hevtun0\") == 0) return -1;\n        }\n    }\n    if (asteriskd_mode_core_managed(config->mode) &&\n        (config->enable_local_dns"],["supervisor/supervisor_xtables.c","static int system_populate_tproxy_prerouting(\n","/* NieFiger: only exact selected tether interfaces, never OUTPUT or all\n * PREROUTING. Rebuilt through the existing owned chain transaction and\n * hot downstream refresh, including native verification and rollback. */\nstatic int system_nf_tether_dns_tproxy(struct asteriskd_system_supervisor *system,\n    enum asteriskd_ip_family family, const char *chain) {\n    const struct asteriskd_config *config = &system->loaded_config.config;\n    if (!config->nf_tether_dns_hijack) return 0;\n    char port[8U];\n    if (snprintf(port, sizeof(port), \"%u\", (unsigned)config->transparent_port) <= 0) return -1;\n    for (size_t i = 0; i < config->hotspot_interface_count; ++i) {\n        const char *name = config->hotspot_interfaces[i];\n        if (strchr(name, '+') != NULL || strcmp(name, \"lo\") == 0 ||\n            strcmp(name, \"asterisk0\") == 0 || strcmp(name, \"hevtun0\") == 0) return -1;\n        bool ignored = false;\n        for (size_t j = 0; j < config->ignored_interface_count; ++j)\n            if (asteriskd_interface_matches_selector(name, config->ignored_interfaces[j])) ignored = true;\n        if (ignored) continue;\n        for (unsigned p = 0; p < 2U; ++p) {\n            const char *protocol = p ? \"tcp\" : \"udp\";\n            if (p && system_append_established_tcp6_dns(system, family, chain, name, false) != 0)\n                return -1;\n            const char *args[] = {\"-i\", name, \"-p\", protocol, \"-m\", protocol, \"--dport\", \"53\",\n                \"-j\", \"TPROXY\", \"--on-port\", port, \"--on-ip\",\n                family == ASTERISKD_IP_FAMILY_IPV4 ? \"0.0.0.0\" : \"::\",\n                \"--tproxy-mark\", ASTERISKD_ROUTE_MATCH};\n            if (asteriskd_supervisor_xtables_zero(system, family, ASTERISKD_IP_TABLE_MANGLE, \"-A\",\n                chain, args, sizeof(args) / sizeof(args[0])) != 0) return -1;\n        }\n    }\n    return 0;\n}\n\nstatic int system_populate_tproxy_prerouting(\n"],["supervisor/supervisor_xtables.c","    if (config->enable_local_dns && !config->dns_enhancement && system_append_dns_tproxy(system, family, chain) != 0) return -1;\n    if (family == ASTERISKD_IP_FAMILY_IPV6 && !config->enable_ipv6) return 0;\n    if (system_append_ipsec_udp_bypass(system, family, chain) != 0) return -1;\n    if (system_append_local_bypass_interval(","    if (config->enable_local_dns && !config->dns_enhancement && system_append_dns_tproxy(system, family, chain) != 0) return -1;\n    if (family == ASTERISKD_IP_FAMILY_IPV6 && !config->enable_ipv6) return 0;\n    if (system_append_ipsec_udp_bypass(system, family, chain) != 0) return -1;\n    if (system_nf_tether_dns_tproxy(system, family, chain) != 0) return -1;\n    if (system_append_local_bypass_interval("],["supervisor/supervisor_xtables.c","static int system_populate_tun_prerouting(\n    struct asteriskd_system_supervisor *system, enum asteriskd_ip_family family,\n    const char *chain, const char *local_begin, const char *local_end) {\n    const struct asteriskd_config *config = &system->loaded_config.config;\n    if (config->dns_enhancement && system_enhanced_dns_prerouting(system, family, chain, false) != 0) return -1;\n    if (config->enable_local_dns && !config->dns_enhancement && system_append_dns_mark(system, family, chain, false) != 0) {\n        return -1;\n    }\n    if (family == ASTERISKD_IP_FAMILY_IPV6 && !config->enable_ipv6) return 0;\n    if (system_append_ipsec_udp_bypass(system, family, chain) != 0) return -1;\n    if (system_append_local_bypass_interval(\n            system, family, chain, local_begin, local_end) != 0) return -1;","/* HEV sends DNS into its unicast route, not TPROXY's local route.\n * Local host addresses and IPv4 directed broadcasts have already been\n * excluded by the upstream live local-bypass interval. Explicit special\n * ranges replace xt_addrtype, which some Android kernels do not provide. */\nstatic int system_nf_tether_dns_hev(struct asteriskd_system_supervisor *system,\n    enum asteriskd_ip_family family, const char *chain) {\n    const struct asteriskd_config *config = &system->loaded_config.config;\n    if (!config->nf_tether_dns_hijack || config->mode != ASTERISKD_MODE_TUN2SOCKS ||\n        (family == ASTERISKD_IP_FAMILY_IPV6 && !config->enable_ipv6)) return 0;\n    static const char *const exclude4[] = {\n        \"0.0.0.0/8\", \"127.0.0.0/8\", \"169.254.0.0/16\", \"224.0.0.0/4\", \"240.0.0.0/4\"\n    };\n    static const char *const unicast6[] = {\"2000::/3\", \"fc00::/7\"};\n    for (size_t i = 0; i < config->hotspot_interface_count; ++i) {\n        const char *name = config->hotspot_interfaces[i];\n        if (strchr(name, '+') != NULL || strcmp(name, \"lo\") == 0 ||\n            strcmp(name, \"asterisk0\") == 0 || strcmp(name, config->helper.value.hev.tunnel_name) == 0) return -1;\n        bool ignored = false;\n        for (size_t j = 0; j < config->ignored_interface_count; ++j)\n            if (asteriskd_interface_matches_selector(name, config->ignored_interfaces[j])) ignored = true;\n        if (ignored) continue;\n        for (unsigned p = 0; p < 2U; ++p) {\n            const char *protocol = p ? \"tcp\" : \"udp\";\n            if (family == ASTERISKD_IP_FAMILY_IPV6) {\n                for (size_t n = 0; n < sizeof(unicast6) / sizeof(unicast6[0]); ++n) {\n                    const char *mark[] = {\"-d\", unicast6[n], \"-i\", name, \"-p\", protocol,\n                        \"-m\", protocol, \"--dport\", \"53\", \"-j\", \"MARK\", \"--set-xmark\", ASTERISKD_ROUTE_MATCH};\n                    const char *stop[] = {\"-d\", unicast6[n], \"-i\", name, \"-p\", protocol,\n                        \"-m\", protocol, \"--dport\", \"53\", \"-j\", \"RETURN\"};\n                    if (asteriskd_supervisor_xtables_zero(system, family, ASTERISKD_IP_TABLE_MANGLE, \"-A\",\n                        chain, mark, sizeof(mark) / sizeof(mark[0])) != 0 ||\n                        asteriskd_supervisor_xtables_zero(system, family, ASTERISKD_IP_TABLE_MANGLE, \"-A\",\n                        chain, stop, sizeof(stop) / sizeof(stop[0])) != 0) return -1;\n                }\n                continue;\n            }\n            for (size_t n = 0; n < sizeof(exclude4) / sizeof(exclude4[0]); ++n) {\n                const char *skip[] = {\"-d\", exclude4[n], \"-i\", name, \"-p\", protocol,\n                    \"-m\", protocol, \"--dport\", \"53\", \"-j\", \"RETURN\"};\n                if (asteriskd_supervisor_xtables_zero(system, family, ASTERISKD_IP_TABLE_MANGLE, \"-A\",\n                    chain, skip, sizeof(skip) / sizeof(skip[0])) != 0) return -1;\n            }\n            const char *mark[] = {\"-i\", name, \"-p\", protocol, \"-m\", protocol, \"--dport\", \"53\",\n                \"-j\", \"MARK\", \"--set-xmark\", ASTERISKD_ROUTE_MATCH};\n            const char *stop[] = {\"-i\", name, \"-p\", protocol, \"-m\", protocol, \"--dport\", \"53\",\n                \"-j\", \"RETURN\"};\n            if (asteriskd_supervisor_xtables_zero(system, family, ASTERISKD_IP_TABLE_MANGLE, \"-A\",\n                chain, mark, sizeof(mark) / sizeof(mark[0])) != 0 ||\n                asteriskd_supervisor_xtables_zero(system, family, ASTERISKD_IP_TABLE_MANGLE, \"-A\",\n                chain, stop, sizeof(stop) / sizeof(stop[0])) != 0) return -1;\n        }\n    }\n    return 0;\n}\n\nstatic int system_populate_tun_prerouting(\n    struct asteriskd_system_supervisor *system, enum asteriskd_ip_family family,\n    const char *chain, const char *local_begin, const char *local_end) {\n    const struct asteriskd_config *config = &system->loaded_config.config;\n    if (config->dns_enhancement && system_enhanced_dns_prerouting(system, family, chain, false) != 0) return -1;\n    if (config->enable_local_dns && !config->dns_enhancement && system_append_dns_mark(system, family, chain, false) != 0) {\n        return -1;\n    }\n    if (family == ASTERISKD_IP_FAMILY_IPV6 && !config->enable_ipv6) return 0;\n    if (system_append_ipsec_udp_bypass(system, family, chain) != 0) return -1;\n    if (system_append_local_bypass_interval(\n            system, family, chain, local_begin, local_end) != 0) return -1;\n    if (system_nf_tether_dns_hev(system, family, chain) != 0) return -1;"],["rules/rules_local.c","    for (size_t index = 0U; index < config->ignored_interface_count; ++index) {\n        if (asteriskd_interface_matches_selector(\n                name, config->ignored_interfaces[index])) return true;\n    }","    // HEV's early DNS rule must not intercept any owned local address,\n    // including those on interfaces otherwise excluded from the route policy.\n    if (config->mode == ASTERISKD_MODE_TUN2SOCKS && config->nf_tether_dns_hijack)\n        return false;\n    for (size_t index = 0U; index < config->ignored_interface_count; ++index) {\n        if (asteriskd_interface_matches_selector(\n                name, config->ignored_interfaces[index])) return true;\n    }"],["supervisor/supervisor_network.c","int asteriskd_supervisor_collect_local_address_set(\n    struct asteriskd_system_supervisor *system,","/* Use the same canonical address set and reconcile interval for the\n * HEV DNS exclusions. On broadcast links protect network and broadcast\n * addresses, including a kernel-supplied nonstandard broadcast address.\n * Do not treat /31 or /32 point-to-point hosts as broadcasts. */\nstatic int system_nf_hev_dns_broadcasts(const struct ifaddrs *entry,\n    struct asteriskd_interface_address *candidates, size_t *count) {\n    if (!(entry->ifa_flags & IFF_BROADCAST) || (entry->ifa_flags & IFF_POINTOPOINT)) return 0;\n    if (!entry->ifa_netmask || entry->ifa_netmask->sa_family != AF_INET) return -1;\n    const uint32_t ip = ntohl(((const struct sockaddr_in *)entry->ifa_addr)->sin_addr.s_addr);\n    const uint32_t mask = ntohl(((const struct sockaddr_in *)entry->ifa_netmask)->sin_addr.s_addr);\n    const uint32_t host = ~mask;\n    if ((host & (host + 1U)) != 0U) return -1;\n    if (host < 3U) return 0;\n    uint32_t values[3] = {ip & mask, (ip & mask) | host, 0U};\n    size_t n = 2U;\n    if (entry->ifa_broadaddr && entry->ifa_broadaddr->sa_family == AF_INET) {\n        uint32_t actual = ntohl(((const struct sockaddr_in *)entry->ifa_broadaddr)->sin_addr.s_addr);\n        if (actual && actual != values[0] && actual != values[1]) values[n++] = actual;\n    }\n    for (size_t i = 0; i < n; ++i) {\n        if (*count >= ASTERISKD_MAX_ADDRESSES) return -1;\n        struct in_addr address = {.s_addr = htonl(values[i])};\n        int size = snprintf(candidates[*count].interface_name,\n            sizeof(candidates[*count].interface_name), \"%s\", entry->ifa_name);\n        if (size <= 0 || (size_t)size >= sizeof(candidates[*count].interface_name) ||\n            !inet_ntop(AF_INET, &address, candidates[*count].address,\n                sizeof(candidates[*count].address))) return -1;\n        ++*count;\n    }\n    return 0;\n}\n\nint asteriskd_supervisor_collect_local_address_set(\n    struct asteriskd_system_supervisor *system,"],["supervisor/supervisor_network.c","        ++count;\n    }\n    freeifaddrs(addresses);\n    char error[128U];\n    return asteriskd_local_address_set_build","        ++count;\n        if (native_family == AF_INET &&\n            system->loaded_config.config.mode == ASTERISKD_MODE_TUN2SOCKS &&\n            system->loaded_config.config.nf_tether_dns_hijack &&\n            system_nf_hev_dns_broadcasts(entry, candidates, &count) != 0) {\n            freeifaddrs(addresses);\n            return -1;\n        }\n    }\n    freeifaddrs(addresses);\n    char error[128U];\n    return asteriskd_local_address_set_build"]]
# Admission must run before telemetry reset, after the control listener is acquired.
# Upgrade the previous cached admission fence in place, if present.
previous_admission = [["supervisor/supervisor.c","#if defined(__linux__) || defined(__ANDROID__)\n","#if defined(__linux__) || defined(__ANDROID__)\n\nextern int nf_gateway_admission_check(int directory);\n"],["supervisor/supervisor.c","    int state_result = system_reset_telemetry_state(\n","    // The global control listener is held. Do not overwrite the old state\n    // or start an owned service if gateway DNS recovery is unresolved.\n    if (system.loaded_config.config.owner == ASTERISKD_OWNER_BOX &&\n        nf_gateway_admission_check(system.store.directory_fd) != 0) {\n        (void)close(listener);\n        *has_early_result = true;\n        (void)system_start_result(early_result, ASTERISKD_CONTROL_RESULT_START_FAILED,\n            \"HEV gateway DNS recovery pending or journal unreadable\", NULL);\n        system_runtime_cleanup(&system);\n        (void)sigprocmask(SIG_SETMASK, &previous, NULL);\n        return 1;\n    }\n\n    int state_result = system_reset_telemetry_state(\n"]]
replacements += [["supervisor/supervisor.c","#if defined(__linux__) || defined(__ANDROID__)\n","#if defined(__linux__) || defined(__ANDROID__)\n\nextern int nf_gateway_admission_check(int directory);\nextern int nf_gateway_startup_reconcile(struct asteriskd_system_supervisor *system);\n"],["supervisor/supervisor.c","    int state_result = system_reset_telemetry_state(\n","    // The global control listener is held. A dirty journal needs the native\n    // action reactor for read-only table inspection before telemetry reset.\n    if (system.loaded_config.config.owner == ASTERISKD_OWNER_BOX &&\n        nf_gateway_admission_check(system.store.directory_fd) != 0) {\n        struct asteriskd_runtime_reactor_backend recovery_backend = system_runtime_reactor_backend();\n        int recovered = -1;\n        if (asteriskd_runtime_create(&system.runtime, &recovery_backend, &system) == 0) {\n            recovered = nf_gateway_startup_reconcile(&system);\n            asteriskd_runtime_destroy(system.runtime);\n            system.runtime = NULL;\n        }\n        if (recovered != 0 || system.shutdown_requested) {\n            (void)close(listener);\n            *has_early_result = true;\n            (void)system_start_result(early_result, ASTERISKD_CONTROL_RESULT_START_FAILED,\n                \"HEV gateway DNS recovery pending or journal unreadable\", NULL);\n            system_runtime_cleanup(&system);\n            (void)sigprocmask(SIG_SETMASK, &previous, NULL);\n            return 1;\n        }\n    }\n\n    int state_result = system_reset_telemetry_state(\n"]]
for prior, current in zip(previous_admission, replacements[-2:]):
    path = root / prior[0]
    source = path.read_text()
    if source.count(current[2]) == 0 and source.count(prior[2]) == 1:
        path.write_text(source.replace(prior[2], current[2], 1))
for name, old, new in replacements:
    path = root / name
    source = path.read_text()
    if source.count(new) == 1:
        continue
    # A cached checkout can already contain the stricter gateway extension.
    if name == "core/config.c":
        if old.startswith('        "bypassPrivateCidrs"') and source.count("        \"bypassPrivateCidrs\", \"appPolicy\", \"nfTetherDnsHijack\", \"nfHevGatewayDnsPort\",\n    };\n    size_t values[13];\n    // Older published boot configs keep their exact original field set.\n    size_t fields = document->tokens[object].child_count;\n    if (fields < 11U || fields > 13U) return -1;") == 1:
            continue
        if old.startswith("    return parse_policy") and source.count("    if (fields >= 12U && parse_bool(document, values[11], &config->nf_tether_dns_hijack) != 0)\n        return -1;\n    if (fields == 13U) {\n        uint32_t port = 0;\n        if (parse_u32(document, values[12], &port) != 0 || port < 1024U || port > 65535U ||\n            !config->nf_tether_dns_hijack) return -1;\n        config->nf_hev_gateway_dns_port = (uint16_t)port;\n    }") == 1:
            continue
    if source.count(old) != 1:
        raise SystemExit("asteriskd DNS patch anchor mismatch: " + name)
    path.write_text(source.replace(old, new, 1))
NF_TETHER_DNS_PATCH

# Wire the opt-in guarded listener to the existing supervisor, never launch a second core.
python3 - "$SRC" <<'NF_GATEWAY_CORE_HOOKS'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
replacements = [["asteriskd.h","    bool nf_tether_dns_hijack;\n","    bool nf_tether_dns_hijack;\n    uint16_t nf_hev_gateway_dns_port; // opt-in staged listener, zero disabled\n"],["core/config.c","        \"bypassPrivateCidrs\", \"appPolicy\", \"nfTetherDnsHijack\",\n    };\n    size_t values[12];\n    // Older published boot configs keep their exact original field set.\n    size_t fields = document->tokens[object].child_count == 12U ? 12U : 11U;","        \"bypassPrivateCidrs\", \"appPolicy\", \"nfTetherDnsHijack\", \"nfHevGatewayDnsPort\",\n    };\n    size_t values[13];\n    // Older published boot configs keep their exact original field set.\n    size_t fields = document->tokens[object].child_count;\n    if (fields < 11U || fields > 13U) return -1;"],["core/config.c","    if (fields == 12U && parse_bool(document, values[11], &config->nf_tether_dns_hijack) != 0)\n        return -1;","    if (fields >= 12U && parse_bool(document, values[11], &config->nf_tether_dns_hijack) != 0)\n        return -1;\n    if (fields == 13U) {\n        uint32_t port = 0;\n        if (parse_u32(document, values[12], &port) != 0 || port < 1024U || port > 65535U ||\n            !config->nf_tether_dns_hijack) return -1;\n        config->nf_hev_gateway_dns_port = (uint16_t)port;\n    }"],["supervisor/supervisor.h","    bool stop_requested;\n    bool automatic_stop_pending;","    struct nf_native_backend *nf_gateway_session;\n    bool stop_requested;\n    bool automatic_stop_pending;"],["supervisor/supervisor.c","extern int nf_gateway_startup_reconcile(struct asteriskd_system_supervisor *system);\n","extern int nf_gateway_startup_reconcile(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_before_core(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_core_identity(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_core_ready(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_after_core_stop(struct asteriskd_system_supervisor *system);\nextern void nf_gateway_runtime_dispose(struct asteriskd_system_supervisor *system);\n"],["supervisor/supervisor.c","    int spawned =\n        asteriskd_process_spawn_system(core_spec, &system->core_process, error, sizeof(error));","    int spawned = nf_gateway_runtime_before_core(system);\n    if (spawned == 0)\n        spawned = asteriskd_process_spawn_system(core_spec, &system->core_process, error, sizeof(error));"],["supervisor/supervisor.c","    system->core_identity_ready = true;\n    *identity = system->core_identity;","    system->core_identity_ready = true;\n    if (nf_gateway_runtime_core_identity(system) != 0)\n        return system_core_start_failed(system, ASTERISKD_CORE_START_FAILURE_IDENTITY,\n            \"gateway DNS core identity checkpoint failed\");\n    *identity = system->core_identity;"],["supervisor/supervisor.c","    if (pumped == 0 && system->readiness_result == ASTERISKD_READINESS_READY) return 0;","    if (pumped == 0 && system->readiness_result == ASTERISKD_READINESS_READY)\n        return nf_gateway_runtime_core_ready(system);"],["supervisor/supervisor.c","static int system_effect_stop_core(void *opaque) {\n    return system_effect_stop_children(opaque, true, false);\n}","static int system_effect_stop_core(void *opaque) {\n    int stopped = system_effect_stop_children(opaque, true, false);\n    return stopped == 0 ? nf_gateway_runtime_after_core_stop(opaque) : stopped;\n}"],["supervisor/supervisor.c","static int system_effect_noop(void *opaque) {\n    (void)opaque;\n    return 0;\n}","static int system_effect_noop(void *opaque) {\n    return nf_gateway_runtime_after_core_stop(opaque);\n}"],["supervisor/supervisor.c","static void system_runtime_cleanup_cycle(struct asteriskd_system_supervisor *system) {\n","static void system_runtime_cleanup_cycle(struct asteriskd_system_supervisor *system) {\n    nf_gateway_runtime_dispose(system);\n"],["core/config.c","    if (config->nf_tether_dns_hijack) {\n","    if (config->nf_hev_gateway_dns_port && config->mode != ASTERISKD_MODE_TUN2SOCKS) return -1;\n    if (config->nf_tether_dns_hijack) {\n"]]
for name, old, new in replacements:
    path = root / name
    source = path.read_text()
    if source.count(new) == 1:
        continue
    if source.count(old) != 1:
        raise SystemExit("asteriskd gateway core hook mismatch: " + name)
    path.write_text(source.replace(old, new, 1))
NF_GATEWAY_CORE_HOOKS

# Publish only after the existing rules are verified; withdraw before quiescing them.
python3 - "$SRC" <<'NF_GATEWAY_RULE_HOOKS'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
replacements = [["supervisor/supervisor.c","extern void nf_gateway_runtime_dispose(struct asteriskd_system_supervisor *system);\n","extern void nf_gateway_runtime_dispose(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_publish(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_withdraw(struct asteriskd_system_supervisor *system);\n"],["supervisor/supervisor.c","    if (asteriskd_supervisor_dns_withdraw(system) != 0) return -1;","    if (nf_gateway_runtime_withdraw(system) != 0) return -1;\n    if (asteriskd_supervisor_dns_withdraw(system) != 0) return -1;"],["supervisor/supervisor_rules.c","int asteriskd_supervisor_effect_rules(\n","extern int nf_gateway_runtime_publish(struct asteriskd_system_supervisor *system);\n\nint asteriskd_supervisor_effect_rules(\n"],["supervisor/supervisor_rules.c","    system->rules_verified = true;\n    if (asteriskd_mode_core_managed(system->loaded_config.config.mode)) {","    system->rules_verified = true;\n    if (nf_gateway_runtime_refresh_finish(system) != 0) {\n        asteriskd_supervisor_log_failure(system, ASTERISKD_COMPONENT_RULES,\n            \"gateway DNS publish failed; withdrawing partial gateway rules\");\n        system->rules_verified = false;\n        return -1;\n    }\n    if (asteriskd_mode_core_managed(system->loaded_config.config.mode)) {"]]
for name, old, new in replacements:
    path = root / name
    source = path.read_text()
    if source.count(new) == 1:
        continue
    if source.count(old) != 1:
        raise SystemExit("asteriskd gateway rule hook mismatch: " + name)
    path.write_text(source.replace(old, new, 1))
NF_GATEWAY_RULE_HOOKS

# Extend the existing app-owned downstream transaction, never run a second reactor.
python3 - "$SRC" <<'NF_GATEWAY_TETHER_HOOKS'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
replacements = [["supervisor/supervisor.c","extern int nf_gateway_runtime_withdraw(struct asteriskd_system_supervisor *system);\n","extern int nf_gateway_runtime_withdraw(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_refresh_begin(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_refresh_finish(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_reconcile(struct asteriskd_system_supervisor *system);\n"],["supervisor/supervisor.c","    system->rules_reconciling = true;\n    memcpy(c->hotspot_interfaces, r.names, sizeof(r.names));","    system->rules_reconciling = true;\n    if (nf_gateway_runtime_refresh_begin(system) != 0) {\n        system->rules_reconciling = false;\n        system->rules_verified = false;\n        system_nf_tether_ack(system, &r, \"rejected\");\n        return -1;\n    }\n    memcpy(c->hotspot_interfaces, r.names, sizeof(r.names));"],["supervisor/supervisor.c","        (bpf || asteriskd_supervisor_reconcile_hotspot_tc(system) == 0)) {\n        system->rules_reconciling = false;\n        system_nf_tether_ack(system, &r, \"applied\");","        (bpf || asteriskd_supervisor_reconcile_hotspot_tc(system) == 0)) {\n        if (nf_gateway_runtime_refresh_finish(system) != 0 ||\n            (c->nf_hev_gateway_dns_port && !system_nf_tether_links_current(&r))) {\n            (void)nf_gateway_runtime_withdraw(system);\n            system->rules_reconciling = false;\n            system->rules_verified = false;\n            system_nf_tether_ack(system, &r, \"rejected\");\n            return -1;\n        }\n        system->rules_reconciling = false;\n        system_nf_tether_ack(system, &r, \"applied\");"],["supervisor/supervisor.c","    rc = bpf ? niefiger_supervisor_refresh_bpf_tether(system, r.names, r.count)\n             : system_nf_tether_replace(system);\n    system->rules_reconciling = false;\n    if (rc != 0) {","    rc = bpf ? niefiger_supervisor_refresh_bpf_tether(system, r.names, r.count)\n             : system_nf_tether_replace(system);\n    if (rc == 0 && c->nf_hev_gateway_dns_port &&\n        (asteriskd_supervisor_reconcile_hotspot_tc(system) != 0 ||\n         nf_gateway_runtime_refresh_finish(system) != 0)) rc = -1;\n    system->rules_reconciling = false;\n    if (rc != 0) {"],["supervisor/supervisor.c","    if (system_nf_tether_refresh(system) != 0) return -1;\n    if (asteriskd_mode_core_managed(system->loaded_config.config.mode)) {","    if (system_nf_tether_refresh(system) != 0 || nf_gateway_runtime_reconcile(system) != 0) {\n        system->rules_verified = false;\n        return -1;\n    }\n    if (asteriskd_mode_core_managed(system->loaded_config.config.mode)) {"]]
for name, old, new in replacements:
    path = root / name
    source = path.read_text()
    if source.count(new) == 1:
        continue
    if source.count(old) != 1:
        raise SystemExit("asteriskd gateway tether hook mismatch: " + name)
    path.write_text(source.replace(old, new, 1))
NF_GATEWAY_TETHER_HOOKS

# Service Control resumes through the existing apply_rules callback.
python3 - "$SRC" <<'NF_GATEWAY_SERVICE_HOOKS'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
replacements = [["supervisor/supervisor_rules.c","extern int nf_gateway_runtime_publish(struct asteriskd_system_supervisor *system);\n","extern int nf_gateway_runtime_publish(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_prepare_rules(struct asteriskd_system_supervisor *system);\nextern int nf_gateway_runtime_refresh_finish(struct asteriskd_system_supervisor *system);\n"],["supervisor/supervisor_rules.c","    if (!system->rules_initialized) system_rules_backend_init(system);\n    if (system->loaded_config.config.dns_enhancement)","    if (!system->rules_initialized) system_rules_backend_init(system);\n    if (nf_gateway_runtime_prepare_rules(system) != 0) {\n        asteriskd_supervisor_log_failure(system, ASTERISKD_COMPONENT_RULES,\n            \"gateway DNS resume blocked: stale downstream, busy conntrack or unverified guard/listener\");\n        return -1;\n    }\n    if (system->loaded_config.config.dns_enhancement)"]]
for name, old, new in replacements:
    path = root / name
    source = path.read_text()
    if source.count(new) == 1:
        continue
    if source.count(old) != 1:
        raise SystemExit("asteriskd gateway service hook mismatch: " + name)
    path.write_text(source.replace(old, new, 1))
NF_GATEWAY_SERVICE_HOOKS

# Bound a Wi-Fi-triggered resume while an existing netlink batch is settling.
# Preserve manual start/stop, schedule/keyguard, and full TUN startup semantics.
python3 - "$SRC" <<'NF_SERVICE_NETWORK_RECOVERY'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
replacements = [["supervisor/supervisor.h","    bool service_resume_requested;","    bool service_resume_requested;\n    uint64_t nf_wifi_resume_deadline;",1],["supervisor/supervisor.c","    if ((system->shutdown_requested || system->manual_stop_pending) &&\n        (action == ASTERISKD_SERVICE_ACTION_START || action == ASTERISKD_SERVICE_ACTION_STOP)) return;","    if (action != ASTERISKD_SERVICE_ACTION_NONE) system->nf_wifi_resume_deadline = 0U;\n    if ((system->shutdown_requested || system->manual_stop_pending) &&\n        (action == ASTERISKD_SERVICE_ACTION_START || action == ASTERISKD_SERVICE_ACTION_STOP)) return;",1],["supervisor/supervisor.c","static void system_service_take_actions(struct asteriskd_system_supervisor *system,\n    struct asteriskd_runtime_delta *delta) {","/* Only automatic Wi-Fi resume of an already paused, live native session.\n * Coordinate with the existing network-event debounce, never wait indefinitely\n * or suppress STOP. The bound is a handover grace, not proof of Internet access.\n */\nstatic void system_nf_wifi_action(struct asteriskd_system_supervisor *system,\n    enum asteriskd_service_action action) {\n    system_service_apply_action(system, action);\n    if (action != ASTERISKD_SERVICE_ACTION_START || system->service_running ||\n        !system->service_resume_requested || system->shutdown_requested ||\n        system->manual_stop_pending || !system->network_opened ||\n        system->loaded_config.config.owner != ASTERISKD_OWNER_BOX) return;\n    uint64_t network_deadline = 0U;\n    int64_t now = 0;\n    if (asteriskd_supervisor_runtime_clock(system, &now) != 0 ||\n        !asteriskd_network_next_deadline(&system->network, &network_deadline) ||\n        network_deadline <= (uint64_t)now) return;\n    uint64_t limit = (uint64_t)now + 1000U;\n    system->nf_wifi_resume_deadline = network_deadline < limit ? network_deadline : limit;\n}\n\nstatic void system_service_take_actions(struct asteriskd_system_supervisor *system,\n    struct asteriskd_runtime_delta *delta) {\n    if (system->nf_wifi_resume_deadline != 0U) {\n        if (system->shutdown_requested || system->manual_stop_pending) {\n            system->service_resume_requested = false;\n            system->nf_wifi_resume_deadline = 0U;\n        } else if (system->service_resume_requested && !system->service_pause_requested) {\n            int64_t now = 0;\n            if (asteriskd_supervisor_runtime_clock(system, &now) == 0 &&\n                (uint64_t)now < system->nf_wifi_resume_deadline) return;\n            system->nf_wifi_resume_deadline = 0U;\n        } else {\n            system->nf_wifi_resume_deadline = 0U;\n        }\n    }",1],["supervisor/supervisor.c","        system_service_apply_action(system,\n            asteriskd_service_control_on_wifi(\n                &system->service_control, transition, &identity));","        system_nf_wifi_action(system,\n            asteriskd_service_control_on_wifi(\n                &system->service_control, transition, &identity));",2],["supervisor/supervisor.c","    uint64_t wifi_deadline = 0U;\n    if (system->wifi_monitor_opened &&\n        asteriskd_wifi_monitor_next_deadline(&system->wifi_monitor, &wifi_deadline)) {","    if (system->nf_wifi_resume_deadline != 0U)\n        system_runtime_min_deadline(deadline, system->nf_wifi_resume_deadline);\n    uint64_t wifi_deadline = 0U;\n    if (system->wifi_monitor_opened &&\n        asteriskd_wifi_monitor_next_deadline(&system->wifi_monitor, &wifi_deadline)) {",1],["supervisor/supervisor.c","    system->manual_stop_pending = true;\n    system->service_start_requested = false;","    system->manual_stop_pending = true;\n    system->nf_wifi_resume_deadline = 0U;\n    system->service_resume_requested = false;\n    system->service_start_requested = false;",1],["supervisor/supervisor.c","    system->shutdown_requested = true;\n    system->service_start_requested = false;\n    if (system->runtime->supervising) {","    system->shutdown_requested = true;\n    system->nf_wifi_resume_deadline = 0U;\n    system->service_resume_requested = false;\n    system->service_start_requested = false;\n    if (system->runtime->supervising) {",1]]
for name, old, new, count in replacements:
    path = root / name
    source = path.read_text()
    if source.count(old) != count:
        raise SystemExit("asteriskd network recovery hook mismatch: " + name)
    path.write_text(source.replace(old, new, count))
NF_SERVICE_NETWORK_RECOVERY

# Exact downstream updates are permitted only in a verified running policy cycle.
# Pause/stop retains priority in the existing native reactor.
python3 - "$SRC" <<'NF_SERVICE_TETHER_REFRESH'
import pathlib, sys, json
path = pathlib.Path(sys.argv[1]) / "supervisor/supervisor.c"
source = path.read_text()
replacements = json.loads(r'''[["        c->service_control.enabled || c->dns_enhancement || c->disable_system_ipv6 ||\n        !system->runtime->supervising || system->state.phase != ASTERISKD_PHASE_RUNNING ||","        c->dns_enhancement || c->disable_system_ipv6 ||\n        !system->runtime->supervising || system->state.phase != ASTERISKD_PHASE_RUNNING ||\n        (c->service_control.enabled && (c->nf_hev_gateway_dns_port ||\n         !system->state.rules.active || !system->service_running ||\n         !system->service_control.desired_running || system->service_pause_requested ||\n         system->service_resume_requested || system->manual_stop_pending ||\n         system->automatic_stop_pending ||\n         atomic_load_explicit(&system->runtime->lifecycle.stop_was_requested, memory_order_acquire) ||\n         (system->runtime->pending_delta.flags & (ASTERISKD_DELTA_SERVICE_PAUSE |\n          ASTERISKD_DELTA_SERVICE_RESUME | ASTERISKD_DELTA_STOP_REQUESTED |\n          ASTERISKD_DELTA_FATAL | ASTERISKD_DELTA_CHILD_EXITED)))) ||"],["static bool system_nf_tether_read(struct asteriskd_system_supervisor *system,","static void system_nf_tether_ack(struct asteriskd_system_supervisor *system,\n    const struct nf_tether_request *r, const char *result);\n\nstatic bool system_nf_tether_read(struct asteriskd_system_supervisor *system,"],["    const struct asteriskd_config *c = &system->loaded_config.config;\n    for (char *item = strtok_r(NULL, \" \\n\", &save); item != NULL;","    const struct asteriskd_config *c = &system->loaded_config.config;\n    if (c->service_control.enabled) {\n        /* Bind to the observed active rule installation and core. */\n        char *core = strtok_r(NULL, \" \\n\", &save);\n        char *generation = strtok_r(NULL, \" \\n\", &save);\n        char expected_core[32], expected_generation[32];\n        (void)snprintf(expected_core, sizeof(expected_core), \"%d\", (int)system->state.children.core.pid);\n        (void)snprintf(expected_generation, sizeof(expected_generation), \"%llu\",\n            (unsigned long long)system->state.rules.generation);\n        if (!system->state.children.core_present || !system->state.rules.active ||\n            core == NULL || generation == NULL || strcmp(core, expected_core) != 0 ||\n            strcmp(generation, expected_generation) != 0 || !system_nf_tether_allowed(system)) {\n            system_nf_tether_ack(system, r, \"deferred\");\n            return false;\n        }\n    }\n    for (char *item = strtok_r(NULL, \" \\n\", &save); item != NULL;"],["    if (!system_nf_tether_read(system, &r)) return 0;","    if (!system_nf_tether_read(system, &r)) return 0;\n    if (!system_nf_tether_allowed(system)) {\n        system_nf_tether_ack(system, &r, \"deferred\");\n        return 0;\n    }"]]''')
for old, new in replacements:
    if source.count(old) != 1:
        raise SystemExit("asteriskd service tether hook mismatch: " + old[:100])
    source = source.replace(old, new, 1)
path.write_text(source)
NF_SERVICE_TETHER_REFRESH

# Atomic ROOT Service Control handoff. Plain shutdown and protocol-2 status
# keep their existing behavior. The special ACK carries only a policy marker.
python3 - "$SRC" <<'NF_SERVICE_SHUTDOWN_HANDOFF'
import pathlib, sys, json
root = pathlib.Path(sys.argv[1])
replacements = json.loads(r'''[["asteriskd.h","    int (*request_shutdown)(void *);\n","    int (*request_shutdown)(void *);\n    const char *(*nf_shutdown_handoff)(void *);\n"],["runtime/control.c","        else if (strcmp(argv[1], \"shutdown\") == 0) invocation->command = ASTERISKD_CLI_SHUTDOWN;","        else if (strcmp(argv[1], \"shutdown\") == 0 || strcmp(argv[1], \"shutdown-handoff\") == 0)\n            invocation->command = ASTERISKD_CLI_SHUTDOWN;"],["runtime/control.c","            backend, context, ASTERISKD_CONTROL_METHOD_SHUTDOWN, \"shutdown\", false);","            backend, context, ASTERISKD_CONTROL_METHOD_SHUTDOWN,\n            strcmp(argv[1], \"shutdown-handoff\") == 0 ? \"shutdown-handoff\" : \"shutdown\", false);"],["runtime/control.c","static bool control_result_valid(const struct asteriskd_control_result *result) {","static bool nf_control_handoff_marker(const char *s, size_t n) {\n    const char *prefixes[] = {\"nf-handoff:waiting\", \"nf-handoff:running\"};\n    for (size_t i = 0; i < 2U; ++i) {\n        size_t p = strlen(prefixes[i]);\n        if (n < p || memcmp(s, prefixes[i], p) != 0) continue;\n        if (n == p) return true;\n        if (n != p + 1U + 130U || s[p] != ':') return false;\n        for (size_t j = p+1U; j < n; ++j)\n            if (!((s[j] >= '0' && s[j] <= '9') || (s[j] >= 'a' && s[j] <= 'f'))) return false;\n        return true;\n    }\n    return false;\n}\nstatic bool control_result_valid(const struct asteriskd_control_result *result) {"],["runtime/control.c","        case ASTERISKD_CONTROL_RESULT_OK:\n            return result->has_snapshot && !result->has_message;","        case ASTERISKD_CONTROL_RESULT_OK:\n            return result->has_snapshot && (!result->has_message ||\n                (result->snapshot.phase == ASTERISKD_PHASE_STOPPED &&\n                 nf_control_handoff_marker(result->message, result->message_length)));"],["runtime/control.c","    bool pending_stop;\n","    bool pending_stop;\n    const char *nf_handoff_marker;\n"],["runtime/control.c","    if (request.method == ASTERISKD_CONTROL_METHOD_SHUTDOWN) {\n        if (server->callbacks.request_shutdown(server->callbacks.context) == 0) {","    if (request.method == ASTERISKD_CONTROL_METHOD_SHUTDOWN) {\n        /* The existing reactor serializes capture and shutdown. */\n        if (strcmp(request.request_id, \"shutdown-handoff\") == 0 &&\n            server->callbacks.nf_shutdown_handoff != NULL) {\n            client->nf_handoff_marker =\n                server->callbacks.nf_shutdown_handoff(server->callbacks.context);\n            client->pending_stop = true;\n            return 0;\n        }\n        if (server->callbacks.request_shutdown(server->callbacks.context) == 0) {"],["runtime/control.c","        if (control_server_encode_response(\n                client, result->code,\n                result->has_snapshot ? &result->snapshot : NULL,\n                result->has_message ? result->message : NULL,\n                result->has_message ? result->message_length : 0U,\n                &line, &line_length) != 0 ||","        const char *message = result->has_message ? result->message : NULL;\n        size_t message_length = result->has_message ? result->message_length : 0U;\n        if (result->code == ASTERISKD_CONTROL_RESULT_OK && client->nf_handoff_marker != NULL) {\n            message = client->nf_handoff_marker;\n            message_length = strlen(message);\n        }\n        if (control_server_encode_response(\n                client, result->code,\n                result->has_snapshot ? &result->snapshot : NULL,\n                message, message_length,\n                &line, &line_length) != 0 ||"],["supervisor/supervisor.c","int asteriskd_supervisor_accept_pump_delta(struct asteriskd_system_supervisor *system,","/* NF_POLICY_SNAPSHOT_BEGIN */\n#define NF_POLICY_BYTES 65U\n#define NF_POLICY_HEX (NF_POLICY_BYTES * 2U)\n#define NF_POLICY_MAX_AGE 120U\nstruct nf_policy_snapshot {\n    uint64_t captured, evaluated, fingerprint;\n    bool wifi_known, connected, keyguard_known, locked, desired;\n    struct asteriskd_wifi_identity wifi;\n};\n\n/* Hash parsed policy values, not structure padding or pointer identities.\n * This is a compatibility check, not an authentication mechanism. */\nstatic uint64_t nf_policy_mix(uint64_t h, uint64_t value) {\n    for (unsigned i = 0; i < 8U; ++i) {\n        h = (h ^ (value & 255U)) * UINT64_C(1099511628211);\n        value >>= 8U;\n    }\n    return h;\n}\nstatic uint64_t nf_policy_cron(uint64_t h, const struct asteriskd_cron_expression *c) {\n    h = nf_policy_mix(h, c->minutes);\n    h = nf_policy_mix(h, c->hours);\n    h = nf_policy_mix(h, c->days_of_month);\n    h = nf_policy_mix(h, c->months);\n    h = nf_policy_mix(h, c->days_of_week);\n    h = nf_policy_mix(h, c->any_day_of_month);\n    return nf_policy_mix(h, c->any_day_of_week);\n}\nstatic uint64_t nf_policy_wifi_rule(uint64_t h, const struct asteriskd_wifi_rule_config *r) {\n    h = nf_policy_mix(h, r->enabled);\n    h = nf_policy_mix(h, r->ssid_count);\n    h = nf_policy_mix(h, r->bssid_count);\n    for (size_t i = 0; i < r->ssid_count && i < ASTERISKD_MAX_WIFI_IDENTIFIERS; ++i) {\n        h = nf_policy_mix(h, r->ssids[i].length);\n        for (size_t j = 0; j < r->ssids[i].length && j < ASTERISKD_MAX_WIFI_SSID_BYTES; ++j)\n            h = nf_policy_mix(h, r->ssids[i].bytes[j]);\n    }\n    for (size_t i = 0; i < r->bssid_count && i < ASTERISKD_MAX_WIFI_IDENTIFIERS; ++i)\n        for (size_t j = 0; j < 6U; ++j) h = nf_policy_mix(h, r->bssids[i][j]);\n    return h;\n}\nstatic uint64_t nf_policy_fingerprint(const struct asteriskd_service_control_config *c) {\n    uint64_t h = UINT64_C(14695981039346656037);\n    h = nf_policy_mix(h, c->enabled);\n    h = nf_policy_mix(h, c->schedule.enabled);\n    h = nf_policy_cron(h, &c->schedule.start);\n    h = nf_policy_cron(h, &c->schedule.stop);\n    h = nf_policy_mix(h, c->wifi.enabled);\n    h = nf_policy_wifi_rule(h, &c->wifi.connect_start);\n    h = nf_policy_wifi_rule(h, &c->wifi.connect_stop);\n    h = nf_policy_wifi_rule(h, &c->wifi.disconnect_start);\n    h = nf_policy_wifi_rule(h, &c->wifi.disconnect_stop);\n    h = nf_policy_mix(h, c->keyguard.enabled);\n    h = nf_policy_mix(h, c->keyguard.lock_start);\n    h = nf_policy_mix(h, c->keyguard.lock_stop);\n    h = nf_policy_mix(h, c->keyguard.unlock_start);\n    return nf_policy_mix(h, c->keyguard.unlock_stop);\n}\nstatic void nf_policy_put64(unsigned char *out, uint64_t v) {\n    for (unsigned i = 0; i < 8U; ++i) { out[7U-i] = (unsigned char)v; v >>= 8U; }\n}\nstatic uint64_t nf_policy_get64(const unsigned char *in) {\n    uint64_t v = 0;\n    for (unsigned i = 0; i < 8U; ++i) v = (v << 8U) | in[i];\n    return v;\n}\nstatic int nf_policy_nibble(char c) {\n    return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1;\n}\nstatic bool nf_policy_encode(const struct nf_policy_snapshot *s, char out[NF_POLICY_HEX+1U]) {\n    if (s->wifi.ssid_length > 32U || (s->wifi.has_ssid && s->wifi.ssid_length == 0U) ||\n        s->evaluated > s->captured || !s->captured || !s->evaluated) return false;\n    unsigned char raw[NF_POLICY_BYTES] = {0};\n    raw[0] = 1U;\n    raw[1] = (s->wifi_known ? 1U : 0U) | (s->connected ? 2U : 0U) |\n        (s->wifi.has_ssid ? 4U : 0U) | (s->wifi.has_bssid ? 8U : 0U) |\n        (s->keyguard_known ? 16U : 0U) | (s->locked ? 32U : 0U) | (s->desired ? 64U : 0U);\n    raw[2] = s->wifi.has_ssid ? (unsigned char)s->wifi.ssid_length : 0U;\n    nf_policy_put64(raw + 3, s->captured);\n    nf_policy_put64(raw + 11, s->evaluated);\n    nf_policy_put64(raw + 19, s->fingerprint);\n    if (raw[2]) memcpy(raw + 27, s->wifi.ssid, raw[2]);\n    if (s->wifi.has_bssid) memcpy(raw + 59, s->wifi.bssid, 6U);\n    const char *hex = \"0123456789abcdef\";\n    for (size_t i = 0; i < sizeof(raw); ++i) {\n        out[i*2U] = hex[raw[i] >> 4U]; out[i*2U+1U] = hex[raw[i] & 15U];\n    }\n    out[NF_POLICY_HEX] = '\\0';\n    return true;\n}\nstatic bool nf_policy_decode(const char *wire, uint64_t now, struct nf_policy_snapshot *s) {\n    if (!wire || strlen(wire) != NF_POLICY_HEX) return false;\n    unsigned char raw[NF_POLICY_BYTES];\n    for (size_t i = 0; i < sizeof(raw); ++i) {\n        int a = nf_policy_nibble(wire[2U*i]), b = nf_policy_nibble(wire[2U*i+1U]);\n        if (a < 0 || b < 0) return false;\n        raw[i] = (unsigned char)((a << 4U) | b);\n    }\n    unsigned f = raw[1], n = raw[2];\n    if (raw[0] != 1U || (f & 128U) || n > 32U || ((f & 4U) != 0U) != (n != 0U) ||\n        ((f & 2U) && !(f & 1U)) || ((f & 12U) && !(f & 2U)) ||\n        ((f & 32U) && !(f & 16U))) return false;\n    uint64_t captured = nf_policy_get64(raw+3), evaluated = nf_policy_get64(raw+11);\n    if (!captured || !evaluated || evaluated > captured || captured > now ||\n        now - captured > NF_POLICY_MAX_AGE) return false;\n    memset(s, 0, sizeof(*s));\n    s->captured = captured; s->evaluated = evaluated; s->fingerprint = nf_policy_get64(raw+19);\n    s->wifi_known = (f & 1U) != 0U; s->connected = (f & 2U) != 0U;\n    s->wifi.has_ssid = (f & 4U) != 0U; s->wifi.has_bssid = (f & 8U) != 0U;\n    s->keyguard_known = (f & 16U) != 0U; s->locked = (f & 32U) != 0U;\n    s->desired = (f & 64U) != 0U;\n    s->wifi.ssid_length = n;\n    if (n) memcpy(s->wifi.ssid, raw+27, n);\n    if (s->wifi.has_bssid) memcpy(s->wifi.bssid, raw+59, 6U);\n    return true;\n}\nstatic enum asteriskd_wifi_transition nf_policy_wifi_transition(bool was_connected, bool connected) {\n    if (!connected) return was_connected ? ASTERISKD_WIFI_TRANSITION_DISCONNECTED :\n        ASTERISKD_WIFI_TRANSITION_BASELINE_DISCONNECTED;\n    return was_connected ? ASTERISKD_WIFI_TRANSITION_ROAMED : ASTERISKD_WIFI_TRANSITION_CONNECTED;\n}\n/* NF_POLICY_SNAPSHOT_END */\n\n/* NF_HANDOFF_DECISION_BEGIN */\nstatic const char *nf_handoff_decision(enum asteriskd_phase phase,\n    bool desired, bool authorized, bool active, bool queued_start,\n    bool resume, bool pause, bool automatic_stop, bool terminal_stop,\n    bool fatal) {\n    if (!authorized || fatal || phase == ASTERISKD_PHASE_FAILED ||\n        phase < ASTERISKD_PHASE_VALIDATING || phase >= ASTERISKD_PHASE_COUNT)\n        return NULL;\n    /* A STOP already accepted by policy takes precedence over phase. */\n    if (!desired) return \"nf-handoff:waiting\";\n    /* Full-cycle TUN stop may have a subsequent accepted START. Never\n     * treat a manual/unknown terminal stop as permission to restart. */\n    if (terminal_stop || automatic_stop)\n        return automatic_stop && queued_start ? \"nf-handoff:running\" : NULL;\n    if (pause && !resume) return NULL;\n    switch (phase) {\n        case ASTERISKD_PHASE_VALIDATING:\n        case ASTERISKD_PHASE_ACQUIRING:\n        case ASTERISKD_PHASE_STARTING:\n        case ASTERISKD_PHASE_APPLYING_RULES:\n        case ASTERISKD_PHASE_RUNNING:\n            return active || queued_start ? \"nf-handoff:running\" : NULL;\n        case ASTERISKD_PHASE_PAUSED:\n        case ASTERISKD_PHASE_STOPPING:\n            return resume ? \"nf-handoff:running\" : NULL;\n        case ASTERISKD_PHASE_STOPPED:\n            return queued_start ? \"nf-handoff:running\" : NULL;\n        default:\n            return NULL;\n    }\n}\n/* NF_HANDOFF_DECISION_END */\n\n/* Capture current-batch deltas as well as already deferred reactor actions.\n * Signals/child exits are dispatched before control, but that batch has not\n * yet been merged into runtime->pending_delta. */\nstatic const char *system_nf_shutdown_handoff(void *opaque) {\n    struct asteriskd_system_supervisor *system = opaque;\n    bool active = system->runtime != NULL && system->runtime->supervising;\n    uint32_t flags = system->nf_handoff_dispatch_flags;\n    enum asteriskd_lifecycle_reason reason = ASTERISKD_LIFECYCLE_REASON_NONE;\n    bool terminal_stop = system->stop_requested;\n    if (active) {\n        flags |= system->runtime->pending_delta.flags;\n        reason = atomic_load_explicit(&system->runtime->lifecycle.terminal_reason,\n            memory_order_acquire);\n        terminal_stop |= atomic_load_explicit(&system->runtime->lifecycle.stop_was_requested,\n            memory_order_acquire);\n    }\n    terminal_stop |= (flags & ASTERISKD_DELTA_STOP_REQUESTED) != 0U;\n    bool fatal = (flags & (ASTERISKD_DELTA_FATAL | ASTERISKD_DELTA_CHILD_EXITED)) != 0U ||\n        (reason != ASTERISKD_LIFECYCLE_REASON_NONE &&\n         reason != ASTERISKD_LIFECYCLE_REASON_CONTROL_STOP);\n    bool authorized = system->loaded_config.config.owner == ASTERISKD_OWNER_BOX &&\n        system->loaded_config.config.service_control.enabled &&\n        !system->shutdown_requested && !system->manual_stop_pending;\n    const char *marker = nf_handoff_decision(system->state.phase,\n        system->service_control.desired_running, authorized, active,\n        system->service_start_requested,\n        system->service_resume_requested || (flags & ASTERISKD_DELTA_SERVICE_RESUME),\n        system->service_pause_requested || (flags & ASTERISKD_DELTA_SERVICE_PAUSE),\n        system->automatic_stop_pending, terminal_stop, fatal);\n    if (marker != NULL) {\n        time_t now = time(NULL);\n        struct asteriskd_service_control_runtime *policy = &system->service_control;\n        struct nf_policy_snapshot s = {0};\n        s.captured = now > 0 ? (uint64_t)now : 0U;\n        s.evaluated = policy->last_evaluated_time > 0 ? (uint64_t)policy->last_evaluated_time : s.captured;\n        if (s.evaluated > s.captured) s.evaluated = s.captured;\n        s.fingerprint = nf_policy_fingerprint(&system->loaded_config.config.service_control);\n        s.wifi_known = policy->wifi_baseline_established;\n        s.connected = s.wifi_known && policy->wifi_connected;\n        if (s.connected) s.wifi = policy->previous_wifi;\n        s.keyguard_known = system->nf_keyguard_known;\n        s.locked = s.keyguard_known && system->nf_keyguard_locked;\n        s.desired = policy->desired_running;\n        char hex[NF_POLICY_HEX+1U];\n        if (nf_policy_encode(&s, hex)) {\n            int n = snprintf(system->nf_handoff_wire, sizeof(system->nf_handoff_wire), \"%s:%s\", marker, hex);\n            marker = n > 0 && (size_t)n < sizeof(system->nf_handoff_wire) ? system->nf_handoff_wire : NULL;\n        } else marker = NULL;\n    }\n    (void)system_runtime_request_shutdown(opaque);\n    return marker;\n}\n\nint asteriskd_supervisor_accept_pump_delta(struct asteriskd_system_supervisor *system,"],["supervisor/supervisor.c","        .request_shutdown = system_runtime_request_shutdown,\n","        .request_shutdown = system_runtime_request_shutdown,\n        .nf_shutdown_handoff = system_nf_shutdown_handoff,\n"],["supervisor/supervisor.h","    bool shutdown_requested;\n","    bool shutdown_requested;\n    uint32_t nf_handoff_dispatch_flags;\n"],["supervisor/supervisor.c","        int64_t now = 0;\n        if (asteriskd_supervisor_runtime_clock(system, &now) != 0 ||\n            asteriskd_control_server_dispatch(system->control, source->fd,\n                (ready & POLLIN) != 0, (ready & POLLOUT) != 0,\n                (ready & (POLLERR | POLLHUP | POLLNVAL)) != 0, (uint64_t)now) != 0) {\n            asteriskd_supervisor_runtime_fatal(delta, ASTERISKD_COMPONENT_CONTROL, \"control dispatch failed\");\n        }","        int64_t now = 0;\n        system->nf_handoff_dispatch_flags = delta->flags;\n        if (asteriskd_supervisor_runtime_clock(system, &now) != 0 ||\n            asteriskd_control_server_dispatch(system->control, source->fd,\n                (ready & POLLIN) != 0, (ready & POLLOUT) != 0,\n                (ready & (POLLERR | POLLHUP | POLLNVAL)) != 0, (uint64_t)now) != 0) {\n            asteriskd_supervisor_runtime_fatal(delta, ASTERISKD_COMPONENT_CONTROL, \"control dispatch failed\");\n        }\n        system->nf_handoff_dispatch_flags = 0U;"],["supervisor/supervisor.h","    uint32_t nf_handoff_dispatch_flags;\n","    uint32_t nf_handoff_dispatch_flags;\n    char nf_handoff_wire[160];\n    bool nf_handoff_restoring, nf_keyguard_known, nf_keyguard_locked;\n"],["supervisor/supervisor.c","    struct asteriskd_system_supervisor *system = context;\n    system_service_apply_action(system,\n        asteriskd_service_control_on_keyguard(&system->service_control, locked, baseline));","    struct asteriskd_system_supervisor *system = context;\n    bool known = system->nf_keyguard_known, previous = system->nf_keyguard_locked;\n    system->nf_keyguard_known = true;\n    system->nf_keyguard_locked = locked;\n    if (baseline && system->nf_handoff_restoring && known) {\n        /* Deduplicate an unchanged level, replay only a net change. */\n        system->service_control.keyguard_event_received = true;\n        system->service_control.keyguard_locked = previous;\n        baseline = false;\n    }\n    system_service_apply_action(system,\n        asteriskd_service_control_on_keyguard(&system->service_control, locked, baseline));"],["supervisor/supervisor.c","    const struct asteriskd_service_control_config *service =\n        &system.loaded_config.config.service_control;\n    if (service->enabled && service->schedule.enabled) {","    const struct asteriskd_service_control_config *service =\n        &system.loaded_config.config.service_control;\n    struct nf_policy_snapshot inherited = {0};\n    const char *handoff_env = getenv(\"NF_SERVICE_HANDOFF\");\n    bool supplied_handoff = handoff_env != NULL;\n    bool valid_handoff = supplied_handoff && !boot && service->enabled && service_now > 0 &&\n        system.loaded_config.config.owner == ASTERISKD_OWNER_BOX &&\n        nf_policy_decode(handoff_env, (uint64_t)service_now, &inherited) &&\n        inherited.desired == initial_start;\n    /* Never forward Wi-Fi identity or the handoff to core/helper processes. */\n    if (supplied_handoff) (void)unsetenv(\"NF_SERVICE_HANDOFF\");\n    if (supplied_handoff && !valid_handoff) {\n        (void)close(listener);\n        *has_early_result = true;\n        (void)system_start_result(early_result, ASTERISKD_CONTROL_RESULT_START_FAILED,\n            \"invalid or expired service control handoff\", NULL);\n        system_runtime_cleanup(&system);\n        (void)sigprocmask(SIG_SETMASK, &previous, NULL);\n        return 1;\n    }\n    system.nf_handoff_restoring = valid_handoff &&\n        inherited.fingerprint == nf_policy_fingerprint(service);\n    if (system.nf_handoff_restoring) {\n        system.service_control.last_evaluated_time = (time_t)inherited.evaluated;\n        system.nf_keyguard_known = inherited.keyguard_known;\n        system.nf_keyguard_locked = inherited.locked;\n        system.service_control.wifi_baseline_established = inherited.wifi_known;\n        system.service_control.wifi_connected = inherited.connected;\n        system.service_control.previous_wifi = inherited.wifi;\n    }\n    if (service->enabled && service->schedule.enabled) {"],["supervisor/supervisor.c","        } else if (!boot) {\n            (void)asteriskd_service_control_on_wifi(\n                &system.service_control, transition, &identity);","        } else if (!boot) {\n            if (system.nf_handoff_restoring && inherited.wifi_known)\n                transition = nf_policy_wifi_transition(inherited.connected,\n                    transition == ASTERISKD_WIFI_TRANSITION_BASELINE_CONNECTED);\n            (void)asteriskd_service_control_on_wifi(\n                &system.service_control, transition, &identity);"],["supervisor/supervisor.c","    if ((service->enabled && service->schedule.enabled && !system.service_timer_fd_owned) ||","    if (system.nf_handoff_restoring) {\n        /* All startup sources are now installed. The native scheduler covers\n         * the interval since the old reactor's last evaluation. */\n        time_t reconciled = time(NULL);\n        if (reconciled != (time_t)-1)\n            (void)asteriskd_service_control_reconcile_time(&system.service_control, reconciled);\n        start_now = system.service_control.desired_running;\n        system.service_running = start_now;\n        system.service_start_requested = false;\n        system.service_pause_requested = false;\n        system.service_resume_requested = false;\n        system.stop_requested = false;\n        system.automatic_stop_pending = false;\n        system.nf_handoff_restoring = false;\n    }\n    if ((service->enabled && service->schedule.enabled && !system.service_timer_fd_owned) ||"],["supervisor/supervisor.c","    asteriskd_control_server_enable_accepting(system.control, true);\n    struct asteriskd_runtime_effect_backend effects = system_runtime_effects(&system);","    /* A handoff may invert start/monitor after gap reconciliation. Do not\n     * expose the initial STOPPED snapshot as ready when a cycle will start. */\n    if (service->enabled && start_now)\n        (void)asteriskd_state_set_phase(&system.state, ASTERISKD_PHASE_VALIDATING);\n    asteriskd_control_server_enable_accepting(system.control, true);\n    struct asteriskd_runtime_effect_backend effects = system_runtime_effects(&system);"],["asteriskd.h","struct asteriskd_service_control_config {\n    bool enabled;\n","struct asteriskd_service_control_config {\n    bool enabled;\n    bool nf_full_cycle;\n"],["core/config.c","    static const char *const names[] = {\"enabled\", \"schedule\", \"wifi\", \"keyguard\"};\n    size_t values[4];\n    if (object_fields(document, object, names, 4U, values) != 0 ||\n        parse_bool(document, values[0], &service_control->enabled) != 0 ||","    static const char *const names[] = {\"enabled\", \"schedule\", \"wifi\", \"keyguard\", \"nfFullCycle\"};\n    size_t values[5];\n    size_t fields = document->tokens[object].child_count;\n    if ((fields != 4U && fields != 5U) ||\n        object_fields(document, object, names, fields, values) != 0 ||\n        parse_bool(document, values[0], &service_control->enabled) != 0 ||\n        (fields == 5U && parse_bool(document, values[4], &service_control->nf_full_cycle) != 0) ||\n        (service_control->nf_full_cycle && !service_control->enabled) ||"],["supervisor/supervisor.c","    if (system->runtime != NULL && system->runtime->supervising &&\n        !system->runtime->lifecycle.stopped &&\n        !atomic_load_explicit(&system->runtime->lifecycle.stop_was_requested, memory_order_acquire) &&\n        !asteriskd_mode_core_managed(system->loaded_config.config.mode) &&\n        (action == ASTERISKD_SERVICE_ACTION_START || action == ASTERISKD_SERVICE_ACTION_STOP)) {","    if (system->runtime != NULL && system->runtime->supervising &&\n        !system->runtime->lifecycle.stopped &&\n        !atomic_load_explicit(&system->runtime->lifecycle.stop_was_requested, memory_order_acquire) &&\n        !asteriskd_mode_core_managed(system->loaded_config.config.mode) &&\n        !(system->loaded_config.config.owner == ASTERISKD_OWNER_BOX &&\n          system->loaded_config.config.service_control.nf_full_cycle) &&\n        (action == ASTERISKD_SERVICE_ACTION_START || action == ASTERISKD_SERVICE_ACTION_STOP)) {"]]''')
for name, old, new in replacements:
    path = root / name
    source = path.read_text()
    if source.count(old) != 1:
        raise SystemExit("asteriskd shutdown handoff hook mismatch: " + name + ": " + old[:100])
    path.write_text(source.replace(old, new, 1))
NF_SERVICE_SHUTDOWN_HANDOFF

# Run the host regression against the fully patched, pinned native sources.
# NDK r25 Binder C headers reference char16_t without including <uchar.h>.
# Supply the standard C17 type in keyguard.c only, on the temporary source tree.
python3 - "$SRC/service/keyguard.c" <<'NF_NDK25_BINDER_TYPES'
import pathlib, sys
path = pathlib.Path(sys.argv[1])
source = path.read_text()
needle = "#ifdef __ANDROID__\n#include <android/binder_ibinder.h>\n"
assert source.count(needle) == 1, "unexpected pinned keyguard header layout"
path.write_text(source.replace(needle, "#ifdef __ANDROID__\n#include <uchar.h>\n#include <android/binder_ibinder.h>\n", 1))
NF_NDK25_BINDER_TYPES

bash "$ROOT/buildScript/test/root_service_handoff.sh" "$SRC"

SOURCES=$(cd "$SRC" && find . -name '*.c' -not -path './.git/*' | LC_ALL=C sort)
# Compile the HEV gateway backend with the pinned supervisor. Runtime activation
# remains gated until owned listener, conntrack and crash recovery are wired.
# The backend includes gateway_journal.c: durable checkpoint before firewall mutation.
# Recovery includes the existing backend; compile once, not both units.
# Same-boot pre-core recovery requires the durable spawn-intent checkpoint.
# Post-core recovery persists verified child identity and checks listener absence.
# Active recovery closes the guard and waits for read-only conntrack drain.
# Inventory also checks candidate connmark masks without allocating them.
# Marked gateway rules and WAL metadata are connected; live mark ownership remains unverified.
# Bounded marked drain is connected to the staged lifecycle; production ownership is not enabled.
# Gateway NAT6 capability is checked independently from core IPv6 routing.
# Marked reservation now checks complete xtables saves and conntrack occupancy.
# Recovery accepts interrupted pre-NAT activation and retries final guard removal.
HEV_GATEWAY_BACKEND="$ROOT/buildScript/experiments/hev-gateway-dns/gateway_recovery.c"

build() { # abi cc-prefix
  local abi=$1 cc=$2
  if [ -n "$ROOTCORE_ABIS" ] && [[ " $ROOTCORE_ABIS " != *" $abi "* ]]; then return; fi
  mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
  ( cd "$SRC" && "$TOOLCHAIN/${cc}${ANDROID_MIN_SDK}-clang" -O2 -flto=full -std=c17 -fPIE -pie -I"$SRC" \
      -Wl,-z,max-page-size=16384 $SOURCES "$HEV_GATEWAY_BACKEND" "$ROOT/buildScript/experiments/hev-gateway-dns/gateway_socket.c" "$ROOT/buildScript/experiments/hev-gateway-dns/gateway_netlink.c" -ldl -lz -o "$ROOT/app/src/main/jniLibs/$abi/libasteriskd.so" )
}

build arm64-v8a  aarch64-linux-android
build armeabi-v7a armv7a-linux-androideabi
build x86_64     x86_64-linux-android
